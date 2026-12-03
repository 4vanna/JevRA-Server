package com.jevra.server.standard;

import com.jevra.server.review.ConfirmedCareerHook;
import com.jevra.server.standard.dto.ProjectOfficialRelationsResponse;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 프로젝트 공식 관계 통합 조회(API-015) 및 HR 승인 근거 철회(API-016) 서비스 (#108, JEV-168).
 */
@Service
public class ProjectOfficialRelationService {

    private static final Logger log = LoggerFactory.getLogger(ProjectOfficialRelationService.class);

    private final JdbcClient jdbcClient;
    private final TransactionTemplate transactionTemplate;
    private final StandardEntityRepository standardEntityRepository;
    private final AiStandardsRefreshClient aiStandardsRefreshClient;
    private final ConfirmedCareerHook confirmedCareerHook;

    public ProjectOfficialRelationService(
            JdbcClient jdbcClient,
            TransactionTemplate transactionTemplate,
            StandardEntityRepository standardEntityRepository,
            AiStandardsRefreshClient aiStandardsRefreshClient,
            ConfirmedCareerHook confirmedCareerHook
    ) {
        this.jdbcClient = jdbcClient;
        this.transactionTemplate = transactionTemplate;
        this.standardEntityRepository = standardEntityRepository;
        this.aiStandardsRefreshClient = aiStandardsRefreshClient;
        this.confirmedCareerHook = confirmedCareerHook;
    }

    /** API-015: 프로젝트별 활성 공식 고객사·도메인·기술 조회 (중복 제거 + 출처 병합). */
    @Transactional(readOnly = true)
    public ProjectOfficialRelationsResponse getOfficialRelations(String projectId) {
        String id = trimToNull(projectId);
        if (id == null) {
            throw StandardEntityException.badRequest("CLIENT_VALIDATION_ERROR", "projectId는 필수입니다.");
        }

        String projectName = jdbcClient.sql("SELECT name FROM project WHERE id = ?")
                .param(id)
                .query(String.class)
                .optional()
                .orElseThrow(() -> StandardEntityException.notFound(
                        "PROJECT_NOT_FOUND",
                        "프로젝트를 찾을 수 없습니다: " + id
                ));

        List<ProjectOfficialRelationsResponse.ClientRelation> clients = loadClients(id);
        List<ProjectOfficialRelationsResponse.DomainRelation> domains = loadDomains(id);
        List<ProjectOfficialRelationsResponse.SkillRelation> skills = loadSkills(id);

        return new ProjectOfficialRelationsResponse(id, projectName, clients, domains, skills);
    }

    /**
     * API-016: HR 승인 공식 관계 근거 1건 철회({@code is_active = FALSE}).
     *
     * <p>{@code SEED} 출처 근거는 {@code 403}으로 차단하고, 철회 커밋 후 {@code catalog_version} 갱신,
     * AI 표준 갱신 통지(AI-005), 그리고 {@code CLIENT}/{@code DOMAIN} 철회 시 해당 프로젝트 참여 직원의
     * CareerGraph 재동기화를 실행한다.
     */
    public void revokeOfficialRelation(String projectId, String relationTypeRaw, String relationIdRaw) {
        String pid = trimToNull(projectId);
        if (pid == null) {
            throw StandardEntityException.badRequest("CLIENT_VALIDATION_ERROR", "projectId는 필수입니다.");
        }
        RelationType relationType = parseRelationType(relationTypeRaw);
        long relationId = parseRelationId(relationIdRaw);

        RevokeCommitResult commitResult = transactionTemplate.execute(tx -> {
            LockedRelationRow row = jdbcClient.sql(
                            "SELECT id, project_id, source, is_active FROM "
                                    + relationType.tableName()
                                    + " WHERE id = ? FOR UPDATE")
                    .param(relationId)
                    .query((rs, rowNum) -> new LockedRelationRow(
                            rs.getLong("id"),
                            rs.getString("project_id"),
                            rs.getString("source"),
                            rs.getBoolean("is_active")
                    ))
                    .optional()
                    .orElseThrow(() -> StandardEntityException.notFound(
                            "OFFICIAL_RELATION_NOT_FOUND",
                            "프로젝트 공식 관계를 찾을 수 없습니다: " + relationType + "/" + relationId
                    ));

            if (!pid.equals(row.projectId()) || !row.isActive()) {
                throw StandardEntityException.notFound(
                        "OFFICIAL_RELATION_NOT_FOUND",
                        "프로젝트 공식 관계를 찾을 수 없습니다: " + relationType + "/" + relationId
                );
            }

            if ("SEED".equals(row.source())) {
                throw StandardEntityException.forbidden(
                        "SEED_RELATION_IMMUTABLE",
                        "회사 표준(SEED) 공식 관계는 철회할 수 없습니다."
                );
            }

            jdbcClient.sql("UPDATE " + relationType.tableName() + " SET is_active = FALSE WHERE id = ?")
                    .param(relationId)
                    .update();

            String newCatalogVersion = standardEntityRepository.bumpCatalogVersion();
            List<ConfirmedCareerHook.ConfirmedCareerEvent> graphSyncEvents = relationType.affectsCareerGraph()
                    ? markAffectedParticipantFilesGraphSyncPending(pid)
                    : List.of();
            return new RevokeCommitResult(newCatalogVersion, graphSyncEvents);
        });

        if (commitResult == null) {
            return;
        }
        if (commitResult.catalogVersion() != null) {
            aiStandardsRefreshClient.notifyRefresh(commitResult.catalogVersion());
        }
        for (ConfirmedCareerHook.ConfirmedCareerEvent event : commitResult.graphSyncEvents()) {
            try {
                confirmedCareerHook.onCareerConfirmed(event);
            } catch (RuntimeException e) {
                log.warn("프로젝트 공식 관계 철회 후 그래프 동기화 실패 — PostgreSQL 철회는 유지됨 "
                                + "(projectId={}, fileId={}, employeeId={}, reason={})",
                        pid, event.fileId(), event.employeeId(), e.getMessage());
            }
        }
    }

    private List<ConfirmedCareerHook.ConfirmedCareerEvent> markAffectedParticipantFilesGraphSyncPending(String projectId) {
        List<ActiveParticipantFile> files = jdbcClient.sql("""
                SELECT DISTINCT pf.id AS file_id, pf.employee_id
                FROM participation p
                JOIN profile_file pf ON pf.employee_id = p.employee_id
                WHERE p.project_id = ?
                  AND p.is_active = TRUE
                  AND p.relation_type IN ('DIRECT', 'COLLABORATION')
                  AND pf.is_active = TRUE
                  AND pf.status = 'COMPLETED'
                ORDER BY pf.employee_id ASC, pf.id ASC
                """)
                .param(projectId)
                .query((rs, rowNum) -> new ActiveParticipantFile(
                        rs.getString("file_id"),
                        rs.getString("employee_id")
                ))
                .list();

        List<ConfirmedCareerHook.ConfirmedCareerEvent> events = new ArrayList<>(files.size());
        for (ActiveParticipantFile file : files) {
            LatestJobRef latestJob = jdbcClient.sql("""
                    UPDATE processing_job
                    SET graph_sync_status = 'PENDING',
                        graph_target_revision = graph_target_revision + 1
                    WHERE id = (
                        SELECT id
                        FROM processing_job
                        WHERE file_id = ?
                        ORDER BY attempt DESC
                        LIMIT 1
                    )
                    RETURNING id, graph_target_revision
                    """)
                    .param(file.fileId())
                    .query((rs, rowNum) -> new LatestJobRef(rs.getString("id"), rs.getInt("graph_target_revision")))
                    .optional()
                    .orElse(null);

            events.add(new ConfirmedCareerHook.ConfirmedCareerEvent(
                    file.fileId(),
                    file.employeeId(),
                    latestJob == null ? null : latestJob.jobId(),
                    latestJob == null ? 1 : latestJob.targetRevision()
            ));
        }
        return events;
    }

    private List<ProjectOfficialRelationsResponse.ClientRelation> loadClients(String projectId) {
        Map<String, ClientAccumulator> grouped = new LinkedHashMap<>();
        jdbcClient.sql("""
                SELECT pc.id AS relation_id,
                       pc.client_id,
                       c.name AS client_name,
                       pc.relationship_kind,
                       pc.source,
                       pc.decision_id,
                       pc.source_file_id
                FROM project_client pc
                JOIN client c ON c.id = pc.client_id
                WHERE pc.project_id = ?
                  AND pc.is_active = TRUE
                ORDER BY c.name ASC, pc.relationship_kind ASC,
                         CASE pc.source WHEN 'SEED' THEN 1 ELSE 2 END ASC,
                         pc.id ASC
                """)
                .param(projectId)
                .query(rs -> {
                    String clientId = rs.getString("client_id");
                    String clientName = rs.getString("client_name");
                    String kind = rs.getString("relationship_kind");
                    String key = clientId + "|" + kind;
                    ClientAccumulator acc = grouped.computeIfAbsent(
                            key,
                            ignored -> new ClientAccumulator(clientId, clientName, kind)
                    );
                    String source = rs.getString("source");
                    acc.sources.add(source);
                    acc.evidenceRows.add(new ProjectOfficialRelationsResponse.EvidenceRow(
                            rs.getLong("relation_id"),
                            source,
                            rs.getString("decision_id"),
                            rs.getString("source_file_id")
                    ));
                });

        return grouped.values().stream()
                .map(acc -> new ProjectOfficialRelationsResponse.ClientRelation(
                        acc.clientId,
                        acc.name,
                        acc.relationshipKind,
                        List.copyOf(acc.sources),
                        List.copyOf(acc.evidenceRows)
                ))
                .toList();
    }

    private List<ProjectOfficialRelationsResponse.DomainRelation> loadDomains(String projectId) {
        Map<String, NamedAccumulator> grouped = new LinkedHashMap<>();
        jdbcClient.sql("""
                SELECT pd.id AS relation_id,
                       pd.domain_id,
                       d.name AS domain_name,
                       pd.source,
                       pd.decision_id,
                       pd.source_file_id
                FROM project_domain pd
                JOIN domain d ON d.id = pd.domain_id
                WHERE pd.project_id = ?
                  AND pd.is_active = TRUE
                ORDER BY d.name ASC,
                         CASE pd.source WHEN 'SEED' THEN 1 ELSE 2 END ASC,
                         pd.id ASC
                """)
                .param(projectId)
                .query(rs -> {
                    String domainId = rs.getString("domain_id");
                    String domainName = rs.getString("domain_name");
                    NamedAccumulator acc = grouped.computeIfAbsent(
                            domainId,
                            ignored -> new NamedAccumulator(domainId, domainName)
                    );
                    String source = rs.getString("source");
                    acc.sources.add(source);
                    acc.evidenceRows.add(new ProjectOfficialRelationsResponse.EvidenceRow(
                            rs.getLong("relation_id"),
                            source,
                            rs.getString("decision_id"),
                            rs.getString("source_file_id")
                    ));
                });

        return grouped.values().stream()
                .map(acc -> new ProjectOfficialRelationsResponse.DomainRelation(
                        acc.targetId,
                        acc.name,
                        List.copyOf(acc.sources),
                        List.copyOf(acc.evidenceRows)
                ))
                .toList();
    }

    private List<ProjectOfficialRelationsResponse.SkillRelation> loadSkills(String projectId) {
        Map<String, NamedAccumulator> grouped = new LinkedHashMap<>();
        jdbcClient.sql("""
                SELECT ps.id AS relation_id,
                       ps.skill_id,
                       s.name AS skill_name,
                       ps.source,
                       ps.decision_id,
                       ps.source_file_id
                FROM project_skill ps
                JOIN skill s ON s.id = ps.skill_id
                WHERE ps.project_id = ?
                  AND ps.is_active = TRUE
                ORDER BY s.name ASC,
                         CASE ps.source WHEN 'SEED' THEN 1 ELSE 2 END ASC,
                         ps.id ASC
                """)
                .param(projectId)
                .query(rs -> {
                    String skillId = rs.getString("skill_id");
                    String skillName = rs.getString("skill_name");
                    NamedAccumulator acc = grouped.computeIfAbsent(
                            skillId,
                            ignored -> new NamedAccumulator(skillId, skillName)
                    );
                    String source = rs.getString("source");
                    acc.sources.add(source);
                    acc.evidenceRows.add(new ProjectOfficialRelationsResponse.EvidenceRow(
                            rs.getLong("relation_id"),
                            source,
                            rs.getString("decision_id"),
                            rs.getString("source_file_id")
                    ));
                });

        return grouped.values().stream()
                .map(acc -> new ProjectOfficialRelationsResponse.SkillRelation(
                        acc.targetId,
                        acc.name,
                        List.copyOf(acc.sources),
                        List.copyOf(acc.evidenceRows)
                ))
                .toList();
    }

    private static RelationType parseRelationType(String raw) {
        String trimmed = trimToNull(raw);
        if (trimmed == null) {
            throw StandardEntityException.badRequest(
                    "CLIENT_VALIDATION_ERROR",
                    "relationType은 CLIENT, DOMAIN, SKILL 중 하나여야 합니다."
            );
        }
        try {
            return RelationType.valueOf(trimmed.toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            throw StandardEntityException.badRequest(
                    "CLIENT_VALIDATION_ERROR",
                    "유효하지 않은 relationType입니다: " + raw + " (CLIENT, DOMAIN, SKILL 중 선택)"
            );
        }
    }

    private static long parseRelationId(String raw) {
        String trimmed = trimToNull(raw);
        if (trimmed == null) {
            throw StandardEntityException.badRequest("CLIENT_VALIDATION_ERROR", "relationId는 양의 정수여야 합니다.");
        }
        try {
            long id = Long.parseLong(trimmed);
            if (id <= 0) {
                throw StandardEntityException.badRequest("CLIENT_VALIDATION_ERROR", "relationId는 양의 정수여야 합니다.");
            }
            return id;
        } catch (NumberFormatException e) {
            throw StandardEntityException.badRequest(
                    "CLIENT_VALIDATION_ERROR",
                    "relationId는 양의 정수여야 합니다: " + raw
            );
        }
    }

    private static String trimToNull(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    private enum RelationType {
        CLIENT("project_client", true),
        DOMAIN("project_domain", true),
        SKILL("project_skill", false);

        private final String tableName;
        private final boolean affectsCareerGraph;

        RelationType(String tableName, boolean affectsCareerGraph) {
            this.tableName = tableName;
            this.affectsCareerGraph = affectsCareerGraph;
        }

        private String tableName() {
            return tableName;
        }

        private boolean affectsCareerGraph() {
            return affectsCareerGraph;
        }
    }

    private record LockedRelationRow(long id, String projectId, String source, boolean isActive) {
    }

    private record RevokeCommitResult(
            String catalogVersion,
            List<ConfirmedCareerHook.ConfirmedCareerEvent> graphSyncEvents
    ) {
    }

    private record ActiveParticipantFile(String fileId, String employeeId) {
    }

    private record LatestJobRef(String jobId, int targetRevision) {
    }

    private static final class ClientAccumulator {
        private final String clientId;
        private final String name;
        private final String relationshipKind;
        private final LinkedHashSet<String> sources = new LinkedHashSet<>();
        private final List<ProjectOfficialRelationsResponse.EvidenceRow> evidenceRows = new ArrayList<>();

        private ClientAccumulator(String clientId, String name, String relationshipKind) {
            this.clientId = clientId;
            this.name = name;
            this.relationshipKind = relationshipKind;
        }
    }

    private static final class NamedAccumulator {
        private final String targetId;
        private final String name;
        private final LinkedHashSet<String> sources = new LinkedHashSet<>();
        private final List<ProjectOfficialRelationsResponse.EvidenceRow> evidenceRows = new ArrayList<>();

        private NamedAccumulator(String targetId, String name) {
            this.targetId = targetId;
            this.name = name;
        }
    }
}
