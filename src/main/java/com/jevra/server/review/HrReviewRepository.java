package com.jevra.server.review;

import com.jevra.server.profile.DecisionMethod;
import com.jevra.server.profile.DecisionStatus;
import com.jevra.server.profile.ReviewClusterStatus;
import com.jevra.server.profile.dto.DecisionCandidateItem;
import com.jevra.server.review.dto.ClusterMentionItem;
import com.jevra.server.review.dto.DecisionDetailResponse;
import com.jevra.server.review.dto.DecisionHistoryItem;
import com.jevra.server.review.dto.PendingReviewItem;
import com.jevra.server.review.dto.ReviewClusterStatusSummary;
import com.jevra.server.review.dto.ReviewClusterSummaryItem;
import com.jevra.server.standard.StandardEntityType;
import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Collectors;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;

/**
 * HR 묶음 검토·개별 판정 검토·이력·별칭·공식 프로젝트 관계 저장소 (#65, JEV-135).
 */
@Repository
public class HrReviewRepository {

    private static final TypeReference<Map<String, Object>> MAP_TYPE = new TypeReference<>() {};
    private static final TypeReference<List<DecisionCandidateItem>> CANDIDATE_LIST_TYPE = new TypeReference<>() {};

    private static final String DECISION_STANDARD_NAME_EXPR = standardNameCase("dl.entity_type", "dl.standard_id");
    private static final String CLUSTER_STANDARD_NAME_EXPR = standardNameCase("rc.entity_type", "rc.resolved_standard_id");

    private final JdbcClient jdbcClient;
    private final ObjectMapper objectMapper;

    public HrReviewRepository(JdbcClient jdbcClient, ObjectMapper objectMapper) {
        this.jdbcClient = jdbcClient;
        this.objectMapper = objectMapper;
    }

    // =========================================================
    // 1. 묶음 검토 목록 / 상세 조회 (API-027, API-028)
    // =========================================================

    public List<ReviewClusterSummaryItem> findClusters(
            ReviewClusterStatus status,
            StandardEntityType entityType,
            String q,
            int page,
            int size
    ) {
        List<Object> params = new ArrayList<>();
        String where = buildClusterWhere(status, entityType, q, params);
        params.add(size);
        params.add((long) page * size);

        String sql = """
                SELECT rc.id AS cluster_id,
                       rc.entity_type,
                       rc.cluster_key,
                       rc.representative_text,
                       rc.mention_count,
                       rc.employee_count,
                       rc.status,
                       rc.resolved_standard_id,
                       """ + CLUSTER_STANDARD_NAME_EXPR + """
                       AS resolved_standard_name,
                       rc.version,
                       rc.resolved_at
                FROM review_cluster rc
                """ + where + """
                ORDER BY CASE rc.status WHEN 'PENDING' THEN 0 WHEN 'CONFIRMED' THEN 1 ELSE 2 END,
                         rc.mention_count DESC,
                         rc.id ASC
                LIMIT ? OFFSET ?
                """;

        List<ClusterSummaryRaw> rawItems = jdbcClient.sql(sql)
                .params(params)
                .query((rs, rowNum) -> new ClusterSummaryRaw(
                        rs.getString("cluster_id"),
                        StandardEntityType.valueOf(rs.getString("entity_type")),
                        rs.getString("cluster_key"),
                        rs.getString("representative_text"),
                        rs.getInt("mention_count"),
                        rs.getInt("employee_count"),
                        ReviewClusterStatus.valueOf(rs.getString("status")),
                        rs.getString("resolved_standard_id"),
                        rs.getString("resolved_standard_name"),
                        rs.getInt("version"),
                        toInstant(rs.getTimestamp("resolved_at"))
                ))
                .list();

        if (rawItems.isEmpty()) {
            return List.of();
        }

        Map<String, List<DecisionCandidateItem>> suggestionsByCluster =
                loadTopSuggestionsByClusterIds(rawItems.stream().map(ClusterSummaryRaw::clusterId).toList());

        return rawItems.stream()
                .map(raw -> new ReviewClusterSummaryItem(
                        raw.clusterId(),
                        raw.entityType(),
                        raw.clusterKey(),
                        raw.representativeText(),
                        raw.mentionCount(),
                        raw.employeeCount(),
                        raw.status(),
                        raw.resolvedStandardId(),
                        raw.resolvedStandardName(),
                        raw.version(),
                        raw.resolvedAt(),
                        suggestionsByCluster.getOrDefault(raw.clusterId(), List.of())
                ))
                .toList();
    }

    public long countClusters(ReviewClusterStatus status, StandardEntityType entityType, String q) {
        List<Object> params = new ArrayList<>();
        String where = buildClusterWhere(status, entityType, q, params);
        Long total = jdbcClient.sql("SELECT COUNT(*) FROM review_cluster rc " + where)
                .params(params)
                .query(Long.class)
                .single();
        return total == null ? 0L : total;
    }

    /** 상태 필터를 제외한 동일 조건(entityType, q) 기준 상태별 묶음 건수 요약. */
    public ReviewClusterStatusSummary summarizeClusters(StandardEntityType entityType, String q) {
        List<Object> params = new ArrayList<>();
        String where = buildClusterWhere(null, entityType, q, params);
        return jdbcClient.sql("""
                SELECT COUNT(*) FILTER (WHERE rc.status = 'PENDING') AS pending,
                       COUNT(*) FILTER (WHERE rc.status = 'CONFIRMED') AS confirmed,
                       COUNT(*) FILTER (WHERE rc.status = 'EXCLUDED') AS excluded,
                       COUNT(*) AS total
                FROM review_cluster rc
                """ + where)
                .params(params)
                .query((rs, rowNum) -> new ReviewClusterStatusSummary(
                        rs.getLong("pending"),
                        rs.getLong("confirmed"),
                        rs.getLong("excluded"),
                        rs.getLong("total")
                ))
                .single();
    }

    public Optional<ClusterHeader> findClusterHeader(String clusterId) {
        return jdbcClient.sql("""
                SELECT rc.id AS cluster_id,
                       rc.entity_type,
                       rc.cluster_key,
                       rc.representative_text,
                       rc.mention_count,
                       rc.employee_count,
                       rc.status,
                       rc.resolved_standard_id,
                       """ + CLUSTER_STANDARD_NAME_EXPR + """
                       AS resolved_standard_name,
                       rc.resolved_by,
                       u.name AS resolved_by_name,
                       rc.resolved_at,
                       rc.version
                FROM review_cluster rc
                LEFT JOIN users u ON u.id = rc.resolved_by
                WHERE rc.id = ?
                """)
                .param(clusterId)
                .query((rs, rowNum) -> new ClusterHeader(
                        rs.getString("cluster_id"),
                        StandardEntityType.valueOf(rs.getString("entity_type")),
                        rs.getString("cluster_key"),
                        rs.getString("representative_text"),
                        rs.getInt("mention_count"),
                        rs.getInt("employee_count"),
                        ReviewClusterStatus.valueOf(rs.getString("status")),
                        rs.getString("resolved_standard_id"),
                        rs.getString("resolved_standard_name"),
                        rs.getObject("resolved_by", Long.class),
                        rs.getString("resolved_by_name"),
                        toInstant(rs.getTimestamp("resolved_at")),
                        rs.getInt("version")
                ))
                .optional();
    }

    public List<ClusterMentionItem> findClusterMentions(String clusterId) {
        return jdbcClient.sql("""
                SELECT dl.id AS decision_id,
                       sr.file_id,
                       sr.employee_id,
                       dl.source_row_id,
                       sr.line,
                       sr.section,
                       sr.subsection,
                       dl.source_field,
                       dl.raw_text,
                       dl.status,
                       dl.hr_reason,
                       dl.standard_id,
                       """ + DECISION_STANDARD_NAME_EXPR + """
                       AS standard_name,
                       dl.confidence,
                       dl.reason,
                       dl.evidence_sentence,
                       sr.cells::text AS cells_json,
                       dl.candidate_ids::text AS candidate_ids_json
                FROM decision_log dl
                JOIN source_row sr ON sr.id = dl.source_row_id
                WHERE dl.review_cluster_id = ?
                  AND dl.is_latest = TRUE
                ORDER BY sr.employee_id ASC, sr.line ASC, dl.id ASC
                """)
                .param(clusterId)
                .query((rs, rowNum) -> new ClusterMentionItem(
                        rs.getString("decision_id"),
                        rs.getString("file_id"),
                        rs.getString("employee_id"),
                        rs.getString("source_row_id"),
                        rs.getInt("line"),
                        rs.getString("section"),
                        rs.getString("subsection"),
                        rs.getString("source_field"),
                        rs.getString("raw_text"),
                        DecisionStatus.valueOf(rs.getString("status")),
                        rs.getString("hr_reason"),
                        rs.getString("standard_id"),
                        rs.getString("standard_name"),
                        rs.getBigDecimal("confidence"),
                        rs.getString("reason"),
                        rs.getString("evidence_sentence"),
                        parseJsonMap(rs.getString("cells_json")),
                        parseCandidates(rs.getString("candidate_ids_json"))
                ))
                .list();
    }

    // =========================================================
    // 2. 개별 검토 대기 목록 / 판정 상세 / 이력 조회
    // =========================================================

    public List<PendingReviewItem> findPendingReviews(
            StandardEntityType entityType,
            String hrReason,
            String employeeId,
            String fileId,
            int page,
            int size
    ) {
        List<Object> params = new ArrayList<>();
        String where = buildPendingReviewWhere(entityType, hrReason, employeeId, fileId, params);
        params.add(size);
        params.add((long) page * size);

        return jdbcClient.sql("""
                SELECT dl.id AS decision_id,
                       sr.file_id,
                       sr.employee_id,
                       dl.review_cluster_id,
                       dl.entity_type,
                       dl.raw_text,
                       dl.hr_reason,
                       dl.confidence,
                       dl.candidate_ids::text AS candidate_ids_json,
                       dl.reason,
                       dl.created_at
                FROM decision_log dl
                JOIN source_row sr ON sr.id = dl.source_row_id
                """ + where + """
                ORDER BY dl.created_at DESC, dl.id ASC
                LIMIT ? OFFSET ?
                """)
                .params(params)
                .query((rs, rowNum) -> new PendingReviewItem(
                        rs.getString("decision_id"),
                        rs.getString("file_id"),
                        rs.getString("employee_id"),
                        rs.getString("review_cluster_id"),
                        StandardEntityType.valueOf(rs.getString("entity_type")),
                        rs.getString("raw_text"),
                        rs.getString("hr_reason"),
                        rs.getBigDecimal("confidence"),
                        parseCandidates(rs.getString("candidate_ids_json")),
                        rs.getString("reason"),
                        toInstant(rs.getTimestamp("created_at"))
                ))
                .list();
    }

    public long countPendingReviews(
            StandardEntityType entityType,
            String hrReason,
            String employeeId,
            String fileId
    ) {
        List<Object> params = new ArrayList<>();
        String where = buildPendingReviewWhere(entityType, hrReason, employeeId, fileId, params);
        Long total = jdbcClient.sql("""
                SELECT COUNT(*)
                FROM decision_log dl
                JOIN source_row sr ON sr.id = dl.source_row_id
                """ + where)
                .params(params)
                .query(Long.class)
                .single();
        return total == null ? 0L : total;
    }

    public Optional<DecisionDetailResponse> findDecisionDetail(String decisionId) {
        return jdbcClient.sql("""
                SELECT dl.id AS decision_id,
                       dl.job_id,
                       sr.file_id,
                       sr.employee_id,
                       dl.review_cluster_id,
                       dl.mention_id,
                       dl.source_field,
                       dl.fragment_index,
                       dl.raw_text,
                       dl.entity_type,
                       dl.standard_id,
                       """ + DECISION_STANDARD_NAME_EXPR + """
                       AS standard_name,
                       dl.status,
                       dl.hr_reason,
                       dl.method,
                       dl.confidence,
                       dl.initial_model_decision,
                       dl.model_version,
                       dl.candidate_ids::text AS candidate_ids_json,
                       dl.evidence_sentence,
                       dl.reason,
                       dl.actor_user_id,
                       u.name AS actor_user_name,
                       dl.previous_decision_id,
                       dl.is_latest,
                       dl.approved_project_id,
                       dl.approved_client_kind,
                       dl.created_at,
                       sr.id AS source_row_id,
                       sr.line,
                       sr.section,
                       sr.subsection,
                       sr.cells::text AS cells_json
                FROM decision_log dl
                JOIN source_row sr ON sr.id = dl.source_row_id
                LEFT JOIN users u ON u.id = dl.actor_user_id
                WHERE dl.id = ?
                """)
                .param(decisionId)
                .query((rs, rowNum) -> new DecisionDetailResponse(
                        rs.getString("decision_id"),
                        rs.getString("job_id"),
                        rs.getString("file_id"),
                        rs.getString("employee_id"),
                        rs.getString("review_cluster_id"),
                        rs.getString("mention_id"),
                        rs.getString("source_field"),
                        rs.getObject("fragment_index", Integer.class),
                        rs.getString("raw_text"),
                        StandardEntityType.valueOf(rs.getString("entity_type")),
                        rs.getString("standard_id"),
                        rs.getString("standard_name"),
                        DecisionStatus.valueOf(rs.getString("status")),
                        rs.getString("hr_reason"),
                        DecisionMethod.valueOf(rs.getString("method")),
                        rs.getBigDecimal("confidence"),
                        rs.getString("initial_model_decision"),
                        rs.getString("model_version"),
                        parseCandidates(rs.getString("candidate_ids_json")),
                        rs.getString("evidence_sentence"),
                        rs.getString("reason"),
                        rs.getObject("actor_user_id", Long.class),
                        rs.getString("actor_user_name"),
                        rs.getString("previous_decision_id"),
                        rs.getBoolean("is_latest"),
                        rs.getString("approved_project_id"),
                        rs.getString("approved_client_kind"),
                        toInstant(rs.getTimestamp("created_at")),
                        new DecisionDetailResponse.SourceRowContext(
                                rs.getString("source_row_id"),
                                rs.getInt("line"),
                                rs.getString("section"),
                                rs.getString("subsection"),
                                parseJsonMap(rs.getString("cells_json"))
                        )
                ))
                .optional();
    }

    public Optional<DecisionAnchor> findDecisionAnchor(String decisionId) {
        return jdbcClient.sql("""
                SELECT dl.id,
                       sr.file_id,
                       sr.employee_id,
                       dl.source_row_id,
                       dl.source_field,
                       COALESCE(dl.fragment_index, -1) AS fragment_key,
                       dl.entity_type,
                       dl.raw_text
                FROM decision_log dl
                JOIN source_row sr ON sr.id = dl.source_row_id
                WHERE dl.id = ?
                """)
                .param(decisionId)
                .query((rs, rowNum) -> new DecisionAnchor(
                        rs.getString("id"),
                        rs.getString("file_id"),
                        rs.getString("employee_id"),
                        rs.getString("source_row_id"),
                        rs.getString("source_field"),
                        rs.getInt("fragment_key"),
                        StandardEntityType.valueOf(rs.getString("entity_type")),
                        rs.getString("raw_text")
                ))
                .optional();
    }

    public List<DecisionHistoryItem> findDecisionHistoryByAnchor(DecisionAnchor anchor) {
        return jdbcClient.sql("""
                SELECT dl.id AS decision_id,
                       dl.previous_decision_id,
                       dl.status,
                       dl.method,
                       dl.hr_reason,
                       dl.standard_id,
                       """ + DECISION_STANDARD_NAME_EXPR + """
                       AS standard_name,
                       dl.confidence,
                       dl.actor_user_id,
                       u.name AS actor_name,
                       dl.reason,
                       dl.approved_project_id,
                       dl.approved_client_kind,
                       dl.is_latest,
                       dl.created_at
                FROM decision_log dl
                LEFT JOIN users u ON u.id = dl.actor_user_id
                WHERE dl.source_row_id = ?
                  AND dl.source_field = ?
                  AND COALESCE(dl.fragment_index, -1) = ?
                ORDER BY dl.is_latest DESC, dl.created_at DESC, dl.id DESC
                """)
                .params(anchor.sourceRowId(), anchor.sourceField(), anchor.fragmentKey())
                .query((rs, rowNum) -> new DecisionHistoryItem(
                        rs.getString("decision_id"),
                        rs.getString("previous_decision_id"),
                        DecisionStatus.valueOf(rs.getString("status")),
                        DecisionMethod.valueOf(rs.getString("method")),
                        rs.getString("hr_reason"),
                        rs.getString("standard_id"),
                        rs.getString("standard_name"),
                        rs.getBigDecimal("confidence"),
                        rs.getObject("actor_user_id", Long.class),
                        rs.getString("actor_name"),
                        rs.getString("reason"),
                        rs.getString("approved_project_id"),
                        rs.getString("approved_client_kind"),
                        rs.getBoolean("is_latest"),
                        toInstant(rs.getTimestamp("created_at"))
                ))
                .list();
    }

    // =========================================================
    // 3. 잠금 · 변경 (트랜잭션 내 호출)
    // =========================================================

    public Optional<LockedCluster> lockClusterForUpdate(String clusterId) {
        return jdbcClient.sql("""
                SELECT id, entity_type, cluster_key, representative_text, status, resolved_standard_id, version
                FROM review_cluster
                WHERE id = ?
                FOR UPDATE
                """)
                .param(clusterId)
                .query((rs, rowNum) -> new LockedCluster(
                        rs.getString("id"),
                        StandardEntityType.valueOf(rs.getString("entity_type")),
                        rs.getString("cluster_key"),
                        rs.getString("representative_text"),
                        ReviewClusterStatus.valueOf(rs.getString("status")),
                        rs.getString("resolved_standard_id"),
                        rs.getInt("version")
                ))
                .optional();
    }

    public List<LockedDecision> lockClusterPendingDecisions(String clusterId) {
        return jdbcClient.sql("""
                SELECT dl.id,
                       dl.job_id,
                       sr.file_id,
                       sr.employee_id,
                       dl.source_row_id,
                       dl.review_cluster_id,
                       dl.mention_id,
                       dl.source_field,
                       dl.fragment_index,
                       dl.raw_text,
                       dl.entity_type,
                       dl.standard_id,
                       dl.status,
                       dl.hr_reason,
                       dl.method,
                       dl.confidence,
                       dl.initial_model_decision,
                       dl.model_version,
                       dl.candidate_ids::text AS candidate_ids_json,
                       dl.mention_payload::text AS mention_payload_json,
                       dl.evidence_sentence,
                       dl.is_latest,
                       dl.approved_project_id,
                       dl.approved_client_kind,
                       sr.cells::text AS source_row_cells_json
                FROM decision_log dl
                JOIN source_row sr ON sr.id = dl.source_row_id
                WHERE dl.review_cluster_id = ?
                  AND dl.is_latest = TRUE
                  AND dl.status = 'REVIEW_REQUIRED'
                ORDER BY dl.id ASC
                FOR UPDATE OF dl
                """)
                .param(clusterId)
                .query(HrReviewRepository::mapLockedDecision)
                .list();
    }

    public Optional<LockedDecision> lockDecisionForUpdate(String decisionId) {
        return jdbcClient.sql("""
                SELECT dl.id,
                       dl.job_id,
                       sr.file_id,
                       sr.employee_id,
                       dl.source_row_id,
                       dl.review_cluster_id,
                       dl.mention_id,
                       dl.source_field,
                       dl.fragment_index,
                       dl.raw_text,
                       dl.entity_type,
                       dl.standard_id,
                       dl.status,
                       dl.hr_reason,
                       dl.method,
                       dl.confidence,
                       dl.initial_model_decision,
                       dl.model_version,
                       dl.candidate_ids::text AS candidate_ids_json,
                       dl.mention_payload::text AS mention_payload_json,
                       dl.evidence_sentence,
                       dl.is_latest,
                       dl.approved_project_id,
                       dl.approved_client_kind,
                       sr.cells::text AS source_row_cells_json
                FROM decision_log dl
                JOIN source_row sr ON sr.id = dl.source_row_id
                WHERE dl.id = ?
                FOR UPDATE OF dl
                """)
                .param(decisionId)
                .query(HrReviewRepository::mapLockedDecision)
                .optional();
    }

    public void deactivateDecision(String decisionId) {
        jdbcClient.sql("UPDATE decision_log SET is_latest = FALSE WHERE id = ?")
                .param(decisionId)
                .update();
    }

    public void insertHrDecision(
            String newDecisionId,
            LockedDecision base,
            DecisionStatus newStatus,
            String hrReason,
            String standardId,
            String reason,
            long actorUserId,
            String approvedProjectId,
            String approvedClientKind
    ) {
        jdbcClient.sql("""
                INSERT INTO decision_log (
                    id, job_id, source_row_id, review_cluster_id,
                    mention_id, source_field, fragment_index, raw_text,
                    entity_type, standard_id, status, hr_reason, method,
                    confidence, initial_model_decision, model_version,
                    candidate_ids, mention_payload, evidence_sentence, reason,
                    actor_user_id, previous_decision_id, is_latest,
                    approved_project_id, approved_client_kind
                )
                VALUES (
                    ?, ?, ?, ?,
                    ?, ?, ?, ?,
                    ?, ?, ?, ?, 'HR',
                    ?, ?, ?,
                    ?::jsonb, ?::jsonb, ?, ?,
                    ?, ?, TRUE,
                    ?, ?
                )
                """)
                .params(
                        newDecisionId,
                        base.jobId(),
                        base.sourceRowId(),
                        base.reviewClusterId(),
                        base.mentionId(),
                        base.sourceField(),
                        base.fragmentIndex(),
                        base.rawText(),
                        base.entityType().name(),
                        standardId,
                        newStatus.name(),
                        hrReason,
                        base.confidence(),
                        base.initialModelDecision(),
                        base.modelVersion(),
                        base.candidateIdsJson() == null ? "[]" : base.candidateIdsJson(),
                        base.mentionPayloadJson(),
                        base.evidenceSentence(),
                        reason,
                        actorUserId,
                        base.id(),
                        approvedProjectId,
                        approvedClientKind
                )
                .update();
    }

    public int updateClusterResolved(
            String clusterId,
            ReviewClusterStatus status,
            String resolvedStandardId,
            long resolvedByUserId
    ) {
        return jdbcClient.sql("""
                UPDATE review_cluster
                SET status = ?,
                    resolved_standard_id = ?,
                    resolved_by = ?,
                    resolved_at = NOW(),
                    version = version + 1
                WHERE id = ?
                RETURNING version
                """)
                .params(status.name(), resolvedStandardId, resolvedByUserId, clusterId)
                .query(Integer.class)
                .single();
    }

    public void reopenCluster(String clusterId) {
        jdbcClient.sql("""
                UPDATE review_cluster
                SET status = 'PENDING',
                    resolved_standard_id = NULL,
                    resolved_by = NULL,
                    resolved_at = NULL,
                    version = version + 1
                WHERE id = ?
                """)
                .param(clusterId)
                .update();
    }

    public void refreshClusterCounts(String clusterId) {
        jdbcClient.sql("""
                UPDATE review_cluster rc
                SET mention_count = stats.mention_count,
                    employee_count = stats.employee_count
                FROM (
                    SELECT COUNT(*) AS mention_count,
                           COUNT(DISTINCT sr.employee_id) AS employee_count
                    FROM decision_log dl
                    JOIN source_row sr ON sr.id = dl.source_row_id
                    WHERE dl.review_cluster_id = ?
                      AND dl.is_latest = TRUE
                ) stats
                WHERE rc.id = ?
                """)
                .params(clusterId, clusterId)
                .update();
    }

    public long countPendingInCluster(String clusterId) {
        Long count = jdbcClient.sql("""
                SELECT COUNT(*)
                FROM decision_log
                WHERE review_cluster_id = ?
                  AND is_latest = TRUE
                  AND status = 'REVIEW_REQUIRED'
                """)
                .param(clusterId)
                .query(Long.class)
                .single();
        return count == null ? 0L : count;
    }

    public Optional<String> findReviewClusterIdByDecisionId(String decisionId) {
        return jdbcClient.sql("SELECT review_cluster_id FROM decision_log WHERE id = ?")
                .param(decisionId)
                .query(String.class)
                .optional();
    }

    public long countConfirmedInCluster(String clusterId) {
        Long count = jdbcClient.sql("""
                SELECT COUNT(*)
                FROM decision_log
                WHERE review_cluster_id = ?
                  AND is_latest = TRUE
                  AND status = 'HR_CONFIRMED'
                """)
                .param(clusterId)
                .query(Long.class)
                .single();
        return count == null ? 0L : count;
    }

    public String findRepresentativeConfirmedStandardId(String clusterId) {
        return jdbcClient.sql("""
                SELECT standard_id
                FROM decision_log
                WHERE review_cluster_id = ?
                  AND is_latest = TRUE
                  AND status = 'HR_CONFIRMED'
                  AND standard_id IS NOT NULL
                ORDER BY created_at DESC, id DESC
                LIMIT 1
                """)
                .param(clusterId)
                .query(String.class)
                .optional()
                .orElse(null);
    }

    // =========================================================
    // 4. 별칭 동기화 · 공식 프로젝트 관계 반영
    // =========================================================

    public int deactivateActiveAliasByKey(StandardEntityType entityType, String lookupKey, String contextKey) {
        return jdbcClient.sql("""
                UPDATE entity_alias
                SET is_active = FALSE,
                    deactivated_at = COALESCE(deactivated_at, NOW())
                WHERE entity_type = ?
                  AND lookup_key = ?
                  AND context_key = ?
                  AND is_active = TRUE
                """)
                .params(entityType.name(), lookupKey, contextKey)
                .update();
    }

    public int deactivateAliasesByDecisionId(String decisionId) {
        return jdbcClient.sql("""
                UPDATE entity_alias
                SET is_active = FALSE,
                    deactivated_at = COALESCE(deactivated_at, NOW())
                WHERE decision_id = ?
                  AND is_active = TRUE
                """)
                .param(decisionId)
                .update();
    }

    public int deactivateAliasesByClusterId(String clusterId) {
        return jdbcClient.sql("""
                UPDATE entity_alias
                SET is_active = FALSE,
                    deactivated_at = COALESCE(deactivated_at, NOW())
                WHERE cluster_id = ?
                  AND is_active = TRUE
                """)
                .param(clusterId)
                .update();
    }

    public Optional<ActiveAliasRef> findActiveAliasByKey(
            StandardEntityType entityType,
            String lookupKey,
            String contextKey
    ) {
        return jdbcClient.sql("""
                SELECT id, standard_id
                FROM entity_alias
                WHERE entity_type = ?
                  AND lookup_key = ?
                  AND context_key = ?
                  AND is_active = TRUE
                LIMIT 1
                """)
                .params(entityType.name(), lookupKey, contextKey)
                .query((rs, rowNum) -> new ActiveAliasRef(rs.getString("id"), rs.getString("standard_id")))
                .optional();
    }

    public void insertHrAlias(
            String aliasId,
            StandardEntityType entityType,
            String standardId,
            String aliasText,
            String lookupKey,
            String contextKey,
            String decisionId,
            String clusterId
    ) {
        jdbcClient.sql("""
                INSERT INTO entity_alias (
                    id, entity_type, standard_id, alias_text, lookup_key, context_key,
                    source, confidence, decision_id, cluster_id, is_active
                )
                VALUES (?, ?, ?, ?, ?, ?, 'HR_CONFIRMED', 1.0000, ?, ?, TRUE)
                """)
                .params(
                        aliasId,
                        entityType.name(),
                        standardId,
                        aliasText,
                        lookupKey,
                        contextKey,
                        decisionId,
                        clusterId
                )
                .update();
    }

    public void insertOfficialProjectClient(
            String projectId,
            String clientId,
            String relationshipKind,
            String decisionId,
            String sourceFileId
    ) {
        jdbcClient.sql("""
                INSERT INTO project_client (
                    project_id, client_id, relationship_kind, source,
                    decision_id, source_file_id, is_active
                )
                VALUES (?, ?, ?, 'HR_CONFIRMED', ?, ?, TRUE)
                """)
                .params(projectId, clientId, relationshipKind, decisionId, sourceFileId)
                .update();
    }

    public void insertOfficialProjectDomain(
            String projectId,
            String domainId,
            String decisionId,
            String sourceFileId
    ) {
        jdbcClient.sql("""
                INSERT INTO project_domain (
                    project_id, domain_id, source,
                    decision_id, source_file_id, is_active
                )
                VALUES (?, ?, 'HR_CONFIRMED', ?, ?, TRUE)
                """)
                .params(projectId, domainId, decisionId, sourceFileId)
                .update();
    }

    public void insertOfficialProjectSkill(
            String projectId,
            String skillId,
            String evidenceJson,
            String decisionId,
            String sourceFileId
    ) {
        jdbcClient.sql("""
                INSERT INTO project_skill (
                    project_id, skill_id, evidence, source,
                    decision_id, source_file_id, is_active
                )
                VALUES (?, ?, ?::jsonb, 'HR_CONFIRMED', ?, ?, TRUE)
                """)
                .params(projectId, skillId, evidenceJson, decisionId, sourceFileId)
                .update();
    }

    public void deactivateOfficialRelationsByDecisionId(String decisionId) {
        jdbcClient.sql("UPDATE project_client SET is_active = FALSE WHERE decision_id = ? AND is_active = TRUE")
                .param(decisionId).update();
        jdbcClient.sql("UPDATE project_domain SET is_active = FALSE WHERE decision_id = ? AND is_active = TRUE")
                .param(decisionId).update();
        jdbcClient.sql("UPDATE project_skill SET is_active = FALSE WHERE decision_id = ? AND is_active = TRUE")
                .param(decisionId).update();
    }

    public boolean revertFileToReviewRequiredIfCompleted(String fileId) {
        int updated = jdbcClient.sql("""
                UPDATE profile_file
                SET status = 'REVIEW_REQUIRED',
                    is_active = FALSE
                WHERE id = ?
                  AND status = 'COMPLETED'
                """)
                .param(fileId)
                .update();
        return updated > 0;
    }

    public String findStandardName(StandardEntityType type, String standardId) {
        if (type == null || standardId == null || standardId.isBlank()) {
            return null;
        }
        String nameCol = type == StandardEntityType.MEMBER_SKILL ? "skill_name" : "name";
        return jdbcClient.sql("SELECT " + nameCol + " FROM " + type.tableName() + " WHERE id = ?")
                .param(standardId)
                .query(String.class)
                .optional()
                .orElse(null);
    }

    public String findUserName(long userId) {
        return jdbcClient.sql("SELECT name FROM users WHERE id = ?")
                .param(userId)
                .query(String.class)
                .optional()
                .orElse("hr-" + userId);
    }

    // =========================================================
    // 5. 내부 헬퍼
    // =========================================================

    private Map<String, List<DecisionCandidateItem>> loadTopSuggestionsByClusterIds(List<String> clusterIds) {
        String placeholders = clusterIds.stream().map(id -> "?").collect(Collectors.joining(", "));
        Map<String, Map<String, DecisionCandidateItem>> merged = new LinkedHashMap<>();

        jdbcClient.sql("""
                SELECT review_cluster_id, candidate_ids::text AS candidate_ids_json
                FROM decision_log
                WHERE review_cluster_id IN (""" + placeholders + """
                )
                  AND is_latest = TRUE
                """)
                .params(clusterIds)
                .query((rs, rowNum) -> {
                    String cid = rs.getString("review_cluster_id");
                    List<DecisionCandidateItem> list = parseCandidates(rs.getString("candidate_ids_json"));
                    Map<String, DecisionCandidateItem> byStd = merged.computeIfAbsent(cid, ignored -> new LinkedHashMap<>());
                    for (DecisionCandidateItem item : list) {
                        if (item == null || item.standardId() == null) {
                            continue;
                        }
                        byStd.merge(item.standardId(), item, (a, b) -> {
                            double pa = a.probability() == null ? -1.0 : a.probability();
                            double pb = b.probability() == null ? -1.0 : b.probability();
                            return pb > pa ? b : a;
                        });
                    }
                    return cid;
                })
                .list();

        Map<String, List<DecisionCandidateItem>> result = new LinkedHashMap<>();
        merged.forEach((cid, byStd) -> {
            List<DecisionCandidateItem> sorted = byStd.values().stream()
                    .sorted(Comparator.comparingDouble((DecisionCandidateItem c) ->
                            c.probability() == null ? -1.0 : c.probability()).reversed()
                            .thenComparing(DecisionCandidateItem::standardId))
                    .limit(5)
                    .toList();
            result.put(cid, sorted);
        });
        return result;
    }

    private static String buildClusterWhere(
            ReviewClusterStatus status,
            StandardEntityType entityType,
            String q,
            List<Object> params
    ) {
        List<String> conditions = new ArrayList<>();
        if (status != null) {
            conditions.add("rc.status = ?");
            params.add(status.name());
        }
        if (entityType != null) {
            conditions.add("rc.entity_type = ?");
            params.add(entityType.name());
        }
        if (q != null && !q.isBlank()) {
            String like = "%" + escapeLike(q.trim()) + "%";
            conditions.add("(rc.representative_text ILIKE ? ESCAPE '\\' OR rc.cluster_key ILIKE ? ESCAPE '\\')");
            params.add(like);
            params.add(like);
        }
        return conditions.isEmpty() ? "" : "WHERE " + String.join(" AND ", conditions) + "\n";
    }

    private static String buildPendingReviewWhere(
            StandardEntityType entityType,
            String hrReason,
            String employeeId,
            String fileId,
            List<Object> params
    ) {
        List<String> conditions = new ArrayList<>();
        conditions.add("dl.is_latest = TRUE");
        conditions.add("dl.status = 'REVIEW_REQUIRED'");
        if (entityType != null) {
            conditions.add("dl.entity_type = ?");
            params.add(entityType.name());
        }
        if (hrReason != null && !hrReason.isBlank()) {
            conditions.add("dl.hr_reason = ?");
            params.add(hrReason.trim());
        }
        if (employeeId != null && !employeeId.isBlank()) {
            conditions.add("sr.employee_id = ?");
            params.add(employeeId.trim());
        }
        if (fileId != null && !fileId.isBlank()) {
            conditions.add("sr.file_id = ?");
            params.add(fileId.trim());
        }
        return "WHERE " + String.join(" AND ", conditions) + "\n";
    }

    private static LockedDecision mapLockedDecision(ResultSet rs, int rowNum) throws SQLException {
        return new LockedDecision(
                rs.getString("id"),
                rs.getString("job_id"),
                rs.getString("file_id"),
                rs.getString("employee_id"),
                rs.getString("source_row_id"),
                rs.getString("review_cluster_id"),
                rs.getString("mention_id"),
                rs.getString("source_field"),
                rs.getObject("fragment_index", Integer.class),
                rs.getString("raw_text"),
                StandardEntityType.valueOf(rs.getString("entity_type")),
                rs.getString("standard_id"),
                DecisionStatus.valueOf(rs.getString("status")),
                rs.getString("hr_reason"),
                DecisionMethod.valueOf(rs.getString("method")),
                rs.getBigDecimal("confidence"),
                rs.getString("initial_model_decision"),
                rs.getString("model_version"),
                rs.getString("candidate_ids_json"),
                rs.getString("mention_payload_json"),
                rs.getString("evidence_sentence"),
                rs.getBoolean("is_latest"),
                rs.getString("approved_project_id"),
                rs.getString("approved_client_kind"),
                rs.getString("source_row_cells_json")
        );
    }

    private static String standardNameCase(String typeCol, String idCol) {
        return """
                CASE
                    WHEN %s IS NULL THEN NULL
                    WHEN %s = 'CLIENT' THEN (SELECT c.name FROM client c WHERE c.id = %s)
                    WHEN %s = 'PROJECT' THEN (SELECT p.name FROM project p WHERE p.id = %s)
                    WHEN %s = 'ROLE' THEN (SELECT r.name FROM role r WHERE r.id = %s)
                    WHEN %s = 'SKILL' THEN (SELECT s.name FROM skill s WHERE s.id = %s)
                    WHEN %s = 'CERTIFICATION' THEN (SELECT cm.name FROM certification_master cm WHERE cm.id = %s)
                    WHEN %s = 'TEAM' THEN (SELECT t.name FROM team t WHERE t.id = %s)
                    WHEN %s = 'DOMAIN' THEN (SELECT d.name FROM domain d WHERE d.id = %s)
                    WHEN %s = 'JOB' THEN (SELECT j.name FROM job j WHERE j.id = %s)
                    WHEN %s = 'JOB_GRADE' THEN (SELECT jg.name FROM job_grade jg WHERE jg.id = %s)
                    WHEN %s = 'SKILLSET' THEN (SELECT ss.name FROM skillset ss WHERE ss.id = %s)
                    WHEN %s = 'MEMBER_SKILL' THEN (SELECT msc.skill_name FROM member_skill_catalog msc WHERE msc.id = %s)
                    ELSE NULL
                END
                """.formatted(
                idCol,
                typeCol, idCol,
                typeCol, idCol,
                typeCol, idCol,
                typeCol, idCol,
                typeCol, idCol,
                typeCol, idCol,
                typeCol, idCol,
                typeCol, idCol,
                typeCol, idCol,
                typeCol, idCol,
                typeCol, idCol
        );
    }

    private static String escapeLike(String input) {
        return input.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_");
    }

    private Map<String, Object> parseJsonMap(String json) {
        if (json == null || json.isBlank()) {
            return Map.of();
        }
        try {
            Map<String, Object> parsed = objectMapper.readValue(json, MAP_TYPE);
            return parsed == null ? Map.of() : parsed;
        } catch (Exception e) {
            return Map.of();
        }
    }

    private List<DecisionCandidateItem> parseCandidates(String json) {
        if (json == null || json.isBlank()) {
            return List.of();
        }
        try {
            List<DecisionCandidateItem> parsed = objectMapper.readValue(json, CANDIDATE_LIST_TYPE);
            return parsed == null ? List.of() : parsed;
        } catch (Exception e) {
            return List.of();
        }
    }

    private static Instant toInstant(Timestamp ts) {
        return ts == null ? null : ts.toInstant();
    }

    public record ClusterHeader(
            String clusterId,
            StandardEntityType entityType,
            String clusterKey,
            String representativeText,
            int mentionCount,
            int employeeCount,
            ReviewClusterStatus status,
            String resolvedStandardId,
            String resolvedStandardName,
            Long resolvedByUserId,
            String resolvedByName,
            Instant resolvedAt,
            int version
    ) {
    }

    public record DecisionAnchor(
            String decisionId,
            String fileId,
            String employeeId,
            String sourceRowId,
            String sourceField,
            int fragmentKey,
            StandardEntityType entityType,
            String rawText
    ) {
    }

    public record LockedCluster(
            String id,
            StandardEntityType entityType,
            String clusterKey,
            String representativeText,
            ReviewClusterStatus status,
            String resolvedStandardId,
            int version
    ) {
    }

    public record LockedDecision(
            String id,
            String jobId,
            String fileId,
            String employeeId,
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
            boolean isLatest,
            String approvedProjectId,
            String approvedClientKind,
            String sourceRowCellsJson
    ) {
    }

    public record ActiveAliasRef(String aliasId, String standardId) {
    }

    private record ClusterSummaryRaw(
            String clusterId,
            StandardEntityType entityType,
            String clusterKey,
            String representativeText,
            int mentionCount,
            int employeeCount,
            ReviewClusterStatus status,
            String resolvedStandardId,
            String resolvedStandardName,
            int version,
            Instant resolvedAt
    ) {
    }
}
