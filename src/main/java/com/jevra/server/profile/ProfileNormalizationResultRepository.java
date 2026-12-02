package com.jevra.server.profile;

import com.jevra.server.profile.dto.DecisionCandidateItem;
import com.jevra.server.profile.dto.DecisionItem;
import com.jevra.server.profile.dto.SourceRowItem;
import com.jevra.server.standard.StandardEntityType;
import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;

/** {@code source_row} · {@code review_cluster} · {@code decision_log} 영속화 및 조회 저장소 (#64, JEV-134). */
@Repository
public class ProfileNormalizationResultRepository {

    private static final TypeReference<Map<String, Object>> MAP_TYPE = new TypeReference<>() {};
    private static final TypeReference<List<DecisionCandidateItem>> CANDIDATE_LIST_TYPE = new TypeReference<>() {};

    /** 다형적 (entity_type, standard_id)에 대응하는 표준 엔티티 명칭 SQL 식. */
    private static final String STANDARD_NAME_EXPR = """
            CASE
                WHEN dl.standard_id IS NULL THEN NULL
                WHEN dl.entity_type = 'CLIENT' THEN (SELECT c.name FROM client c WHERE c.id = dl.standard_id)
                WHEN dl.entity_type = 'PROJECT' THEN (SELECT p.name FROM project p WHERE p.id = dl.standard_id)
                WHEN dl.entity_type = 'ROLE' THEN (SELECT r.name FROM role r WHERE r.id = dl.standard_id)
                WHEN dl.entity_type = 'SKILL' THEN (SELECT s.name FROM skill s WHERE s.id = dl.standard_id)
                WHEN dl.entity_type = 'CERTIFICATION' THEN (SELECT cm.name FROM certification_master cm WHERE cm.id = dl.standard_id)
                WHEN dl.entity_type = 'TEAM' THEN (SELECT t.name FROM team t WHERE t.id = dl.standard_id)
                WHEN dl.entity_type = 'DOMAIN' THEN (SELECT d.name FROM domain d WHERE d.id = dl.standard_id)
                WHEN dl.entity_type = 'JOB' THEN (SELECT j.name FROM job j WHERE j.id = dl.standard_id)
                WHEN dl.entity_type = 'JOB_GRADE' THEN (SELECT jg.name FROM job_grade jg WHERE jg.id = dl.standard_id)
                WHEN dl.entity_type = 'SKILLSET' THEN (SELECT ss.name FROM skillset ss WHERE ss.id = dl.standard_id)
                WHEN dl.entity_type = 'MEMBER_SKILL' THEN (SELECT msc.skill_name FROM member_skill_catalog msc WHERE msc.id = dl.standard_id)
                ELSE NULL
            END
            """;

    private static final String DECISION_SELECT_COLUMNS = """
            SELECT dl.id AS decision_id,
                   dl.job_id,
                   sr.file_id,
                   sr.employee_id,
                   dl.source_row_id,
                   sr.line,
                   sr.section,
                   dl.review_cluster_id,
                   dl.mention_id,
                   dl.source_field,
                   dl.fragment_index,
                   dl.raw_text,
                   dl.entity_type,
                   dl.standard_id,
                   """ + STANDARD_NAME_EXPR + """
                   AS standard_name,
                   dl.status,
                   dl.hr_reason,
                   dl.method,
                   dl.confidence,
                   dl.model_version,
                   dl.candidate_ids::text AS candidate_ids_json,
                   dl.evidence_sentence,
                   dl.reason,
                   dl.actor_user_id,
                   u.name AS actor_user_name,
                   dl.previous_decision_id,
                   dl.is_latest,
                   dl.created_at
            FROM decision_log dl
            JOIN source_row sr ON sr.id = dl.source_row_id
            LEFT JOIN users u ON u.id = dl.actor_user_id
            """;

    private final JdbcClient jdbcClient;
    private final ObjectMapper objectMapper;

    public ProfileNormalizationResultRepository(JdbcClient jdbcClient, ObjectMapper objectMapper) {
        this.jdbcClient = jdbcClient;
        this.objectMapper = objectMapper;
    }

    /** 재정규화 시 이전 최신 판정 체인 및 클러스터 카운트 재계산에 필요한 링크 정보. */
    public record PriorDecisionLink(
            String decisionId,
            String sourceRowId,
            String sourceField,
            int fragmentIndexKey,
            String reviewClusterId
    ) {
    }

    /** {@code decision_log} 단건 삽입 파라미터. */
    public record DecisionInsertParams(
            String id,
            String jobId,
            String sourceRowId,
            String reviewClusterId,
            String mentionId,
            String sourceField,
            Integer fragmentIndex,
            String rawText,
            StandardEntityType entityType,
            String standardId,
            DecisionStatus status,
            String hrReason,
            DecisionMethod method,
            BigDecimal confidence,
            String initialModelDecision,
            String modelVersion,
            String candidateIdsJson,
            String mentionPayloadJson,
            String evidenceSentence,
            String reason,
            String previousDecisionId
    ) {
    }

    /**
     * {@code (file_id, line)} 기준으로 {@code source_row}를 upsert하고 실제 저장된 {@code id}를 반환한다.
     * 재정규화 시 기존 {@code source_row.id}를 유지해 {@code decision_log} 이력 참조를 보존한다.
     */
    public String upsertSourceRow(
            String candidateId,
            String fileId,
            String employeeId,
            int line,
            String section,
            String subsection,
            String cellsJson
    ) {
        return jdbcClient.sql("""
                INSERT INTO source_row (id, file_id, employee_id, line, section, subsection, cells)
                VALUES (?, ?, ?, ?, ?, ?, ?::jsonb)
                ON CONFLICT (file_id, line) DO UPDATE
                SET section = EXCLUDED.section,
                    subsection = EXCLUDED.subsection,
                    cells = EXCLUDED.cells
                RETURNING id
                """)
                .params(candidateId, fileId, employeeId, line, section, subsection, cellsJson)
                .query(String.class)
                .single();
    }

    /** 파일에 속한 현재 최신({@code is_latest = true}) 판정 목록을 조회한다. */
    public List<PriorDecisionLink> findLatestDecisionLinksByFile(String fileId) {
        return jdbcClient.sql("""
                SELECT dl.id,
                       dl.source_row_id,
                       dl.source_field,
                       COALESCE(dl.fragment_index, -1) AS fragment_index_key,
                       dl.review_cluster_id
                FROM decision_log dl
                JOIN source_row sr ON sr.id = dl.source_row_id
                WHERE sr.file_id = ?
                  AND dl.is_latest = TRUE
                """)
                .param(fileId)
                .query((rs, rowNum) -> new PriorDecisionLink(
                        rs.getString("id"),
                        rs.getString("source_row_id"),
                        rs.getString("source_field"),
                        rs.getInt("fragment_index_key"),
                        rs.getString("review_cluster_id")
                ))
                .list();
    }

    /** 재정규화 결과를 적재하기 전에 해당 파일의 기존 최신 판정을 모두 {@code is_latest = false}로 전환한다. */
    public int deactivateLatestDecisionsByFile(String fileId) {
        return jdbcClient.sql("""
                UPDATE decision_log
                SET is_latest = FALSE
                WHERE is_latest = TRUE
                  AND source_row_id IN (
                      SELECT id FROM source_row WHERE file_id = ?
                  )
                """)
                .param(fileId)
                .update();
    }

    /** 단일 판정의 {@code is_latest}를 {@code false}로 변경한다 (동일 배치 내 중복 조각 방어용). */
    public void deactivateDecision(String decisionId) {
        jdbcClient.sql("UPDATE decision_log SET is_latest = FALSE WHERE id = ?")
                .param(decisionId)
                .update();
    }

    /**
     * {@code (entity_type, cluster_key)} 기준 {@code review_cluster}를 생성하거나 기존 묶음을 재사용/재오픈한다.
     */
    public String upsertReviewCluster(
            String candidateId,
            StandardEntityType entityType,
            String clusterKey,
            String representativeText
    ) {
        return jdbcClient.sql("""
                INSERT INTO review_cluster (
                    id, entity_type, cluster_key, representative_text,
                    mention_count, employee_count, status, version
                )
                VALUES (?, ?, ?, ?, 0, 0, 'PENDING', 1)
                ON CONFLICT (entity_type, cluster_key) DO UPDATE
                SET status = 'PENDING',
                    resolved_standard_id = NULL,
                    resolved_by = NULL,
                    resolved_at = NULL,
                    version = CASE
                        WHEN review_cluster.status <> 'PENDING' THEN review_cluster.version + 1
                        ELSE review_cluster.version
                    END
                RETURNING id
                """)
                .params(candidateId, entityType.name(), clusterKey, representativeText)
                .query(String.class)
                .single();
    }

    /** {@code decision_log} 단건을 append-only로 삽입한다. */
    public void insertDecisionLog(DecisionInsertParams p) {
        jdbcClient.sql("""
                INSERT INTO decision_log (
                    id, job_id, source_row_id, review_cluster_id,
                    mention_id, source_field, fragment_index, raw_text,
                    entity_type, standard_id, status, hr_reason, method,
                    confidence, initial_model_decision, model_version,
                    candidate_ids, mention_payload, evidence_sentence, reason,
                    actor_user_id, previous_decision_id, is_latest
                )
                VALUES (
                    ?, ?, ?, ?,
                    ?, ?, ?, ?,
                    ?, ?, ?, ?, ?,
                    ?, ?, ?,
                    ?::jsonb, ?::jsonb, ?, ?,
                    NULL, ?, TRUE
                )
                """)
                .params(
                        p.id(),
                        p.jobId(),
                        p.sourceRowId(),
                        p.reviewClusterId(),
                        p.mentionId(),
                        p.sourceField(),
                        p.fragmentIndex(),
                        p.rawText(),
                        p.entityType().name(),
                        p.standardId(),
                        p.status().name(),
                        p.hrReason(),
                        p.method().name(),
                        p.confidence(),
                        p.initialModelDecision(),
                        p.modelVersion(),
                        p.candidateIdsJson(),
                        p.mentionPayloadJson(),
                        p.evidenceSentence(),
                        p.reason(),
                        p.previousDecisionId()
                )
                .update();
    }

    /**
     * 영향받은 {@code review_cluster}들의 {@code mention_count}와 {@code employee_count}를
     * 최신({@code is_latest = true}) 검토 대기({@code REVIEW_REQUIRED}) 판정 기준으로 재집계한다.
     */
    public void refreshReviewClusterCounts(Collection<String> clusterIds) {
        if (clusterIds == null || clusterIds.isEmpty()) {
            return;
        }
        // 결정적 순서로 잠금해 동시 업로드 시 교착 상태를 방지한다.
        for (String clusterId : new TreeSet<>(clusterIds)) {
            jdbcClient.sql("""
                    UPDATE review_cluster rc
                    SET mention_count = stats.mention_count,
                        employee_count = stats.employee_count
                    FROM (
                        SELECT COUNT(*)::int AS mention_count,
                               COUNT(DISTINCT sr.employee_id)::int AS employee_count
                        FROM decision_log dl
                        JOIN source_row sr ON sr.id = dl.source_row_id
                        WHERE dl.review_cluster_id = ?
                          AND dl.is_latest = TRUE
                          AND dl.status = 'REVIEW_REQUIRED'
                    ) stats
                    WHERE rc.id = ?
                    """)
                    .params(clusterId, clusterId)
                    .update();
        }
    }

    /** API-023: 파일별 원문 추출 행 페이지 조회. */
    public List<SourceRowItem> findSourceRowsByFile(String fileId, String section, int page, int size) {
        List<Object> params = new ArrayList<>();
        StringBuilder sql = new StringBuilder("""
                SELECT sr.id AS source_row_id,
                       sr.file_id,
                       sr.employee_id,
                       sr.line,
                       sr.section,
                       sr.subsection,
                       sr.cells::text AS cells_json,
                       COALESCE(ds.decision_count, 0) AS decision_count,
                       COALESCE(ds.pending_review_count, 0) AS pending_review_count
                FROM source_row sr
                LEFT JOIN LATERAL (
                    SELECT COUNT(*) AS decision_count,
                           COUNT(*) FILTER (WHERE dl.status = 'REVIEW_REQUIRED') AS pending_review_count
                    FROM decision_log dl
                    WHERE dl.source_row_id = sr.id
                      AND dl.is_latest = TRUE
                ) ds ON TRUE
                WHERE sr.file_id = ?
                """);
        params.add(fileId);
        if (section != null && !section.isBlank()) {
            sql.append("  AND sr.section = ?\n");
            params.add(section.trim());
        }
        sql.append("ORDER BY sr.line ASC, sr.id ASC\nLIMIT ? OFFSET ?");
        params.add(size);
        params.add((long) page * size);

        return jdbcClient.sql(sql.toString())
                .params(params)
                .query(this::mapSourceRowItem)
                .list();
    }

    public long countSourceRowsByFile(String fileId, String section) {
        List<Object> params = new ArrayList<>();
        StringBuilder sql = new StringBuilder("SELECT COUNT(*) FROM source_row sr WHERE sr.file_id = ?");
        params.add(fileId);
        if (section != null && !section.isBlank()) {
            sql.append(" AND sr.section = ?");
            params.add(section.trim());
        }
        Long count = jdbcClient.sql(sql.toString())
                .params(params)
                .query(Long.class)
                .single();
        return count == null ? 0L : count;
    }

    /**
     * API-024(파일별 판정 목록) 및 후속 API-065(HR 전체 판정 이력) 공용 다조건 판정 목록 조회.
     *
     * <p>{@code page} 또는 {@code size}가 {@code null}이면 {@code LIMIT/OFFSET} 없이 조건에 일치하는 전체 건을 반환한다.
     */
    public List<DecisionItem> findDecisions(DecisionSearchFilter filter, Integer page, Integer size) {
        List<Object> params = new ArrayList<>();
        String where = buildDecisionWhereClause(filter, params);
        String orderBy = (filter.fileId() != null && !filter.fileId().isBlank())
                ? "ORDER BY sr.line ASC, dl.source_field ASC, COALESCE(dl.fragment_index, -1) ASC, dl.created_at DESC, dl.id DESC\n"
                : "ORDER BY dl.created_at DESC, dl.id DESC\n";

        StringBuilder sql = new StringBuilder(DECISION_SELECT_COLUMNS).append(where).append(orderBy);
        if (page != null && size != null) {
            sql.append("LIMIT ? OFFSET ?");
            params.add(size);
            params.add((long) page * size);
        }

        return jdbcClient.sql(sql.toString())
                .params(params)
                .query(this::mapDecisionItem)
                .list();
    }

    /** API-024 및 후속 API-065 공용 다조건 판정 건수 집계. */
    public long countDecisions(DecisionSearchFilter filter) {
        List<Object> params = new ArrayList<>();
        String where = buildDecisionWhereClause(filter, params);
        Long count = jdbcClient.sql("""
                SELECT COUNT(*)
                FROM decision_log dl
                JOIN source_row sr ON sr.id = dl.source_row_id
                """ + where)
                .params(params)
                .query(Long.class)
                .single();
        return count == null ? 0L : count;
    }

    private static String buildDecisionWhereClause(DecisionSearchFilter filter, List<Object> params) {
        List<String> conditions = new ArrayList<>();
        if (filter.fileId() != null && !filter.fileId().isBlank()) {
            conditions.add("sr.file_id = ?");
            params.add(filter.fileId().trim());
        }
        if (filter.employeeId() != null && !filter.employeeId().isBlank()) {
            conditions.add("sr.employee_id = ?");
            params.add(filter.employeeId().trim());
        }
        if (filter.status() != null) {
            conditions.add("dl.status = ?");
            params.add(filter.status().name());
        }
        if (filter.entityType() != null) {
            conditions.add("dl.entity_type = ?");
            params.add(filter.entityType().name());
        }
        if (filter.method() != null) {
            conditions.add("dl.method = ?");
            params.add(filter.method().name());
        }
        if (filter.latestOnly()) {
            conditions.add("dl.is_latest = TRUE");
        }
        if (filter.from() != null) {
            conditions.add("dl.created_at >= ?");
            params.add(Timestamp.from(filter.from()));
        }
        if (filter.to() != null) {
            conditions.add("dl.created_at <= ?");
            params.add(Timestamp.from(filter.to()));
        }
        if (filter.query() != null && !filter.query().isBlank()) {
            String like = "%" + escapeLike(filter.query().trim()) + "%";
            conditions.add("(dl.raw_text ILIKE ? ESCAPE '\\' OR COALESCE(dl.standard_id, '') ILIKE ? ESCAPE '\\' OR COALESCE("
                    + STANDARD_NAME_EXPR + ", '') ILIKE ? ESCAPE '\\')");
            params.add(like);
            params.add(like);
            params.add(like);
        }
        if (conditions.isEmpty()) {
            return "";
        }
        return "WHERE " + String.join(" AND ", conditions) + "\n";
    }

    private static String escapeLike(String raw) {
        return raw.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_");
    }

    private SourceRowItem mapSourceRowItem(ResultSet rs, int rowNum) throws SQLException {
        return new SourceRowItem(
                rs.getString("source_row_id"),
                rs.getString("file_id"),
                rs.getString("employee_id"),
                rs.getInt("line"),
                rs.getString("section"),
                rs.getString("subsection"),
                parseCells(rs.getString("cells_json")),
                rs.getLong("decision_count"),
                rs.getLong("pending_review_count")
        );
    }

    private DecisionItem mapDecisionItem(ResultSet rs, int rowNum) throws SQLException {
        Integer fragmentIndex = rs.getObject("fragment_index", Integer.class);
        Long actorUserId = rs.getObject("actor_user_id", Long.class);
        BigDecimal confidence = rs.getBigDecimal("confidence");
        Timestamp createdAt = rs.getTimestamp("created_at");

        return new DecisionItem(
                rs.getString("decision_id"),
                rs.getString("job_id"),
                rs.getString("file_id"),
                rs.getString("employee_id"),
                rs.getString("source_row_id"),
                rs.getInt("line"),
                rs.getString("section"),
                rs.getString("review_cluster_id"),
                rs.getString("mention_id"),
                rs.getString("source_field"),
                fragmentIndex,
                rs.getString("raw_text"),
                StandardEntityType.valueOf(rs.getString("entity_type")),
                rs.getString("standard_id"),
                rs.getString("standard_name"),
                DecisionStatus.valueOf(rs.getString("status")),
                rs.getString("hr_reason"),
                DecisionMethod.valueOf(rs.getString("method")),
                confidence,
                rs.getString("model_version"),
                parseCandidates(rs.getString("candidate_ids_json")),
                rs.getString("evidence_sentence"),
                rs.getString("reason"),
                actorUserId,
                rs.getString("actor_user_name"),
                rs.getString("previous_decision_id"),
                rs.getBoolean("is_latest"),
                createdAt == null ? null : createdAt.toInstant()
        );
    }

    private Map<String, Object> parseCells(String json) {
        if (json == null || json.isBlank()) {
            return Map.of();
        }
        Map<String, Object> parsed = objectMapper.readValue(json, MAP_TYPE);
        return parsed == null ? Map.of() : Collections.unmodifiableMap(new LinkedHashMap<>(parsed));
    }

    private List<DecisionCandidateItem> parseCandidates(String json) {
        if (json == null || json.isBlank()) {
            return List.of();
        }
        List<DecisionCandidateItem> parsed = objectMapper.readValue(json, CANDIDATE_LIST_TYPE);
        return parsed == null ? List.of() : List.copyOf(parsed);
    }
}
