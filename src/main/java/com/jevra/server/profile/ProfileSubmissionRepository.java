package com.jevra.server.profile;

import com.jevra.server.profile.dto.ProfileSubmissionDetailResponse;
import com.jevra.server.profile.dto.ProfileSubmissionListItem;
import com.jevra.server.profile.dto.TeamLeadSubmissionListItem;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.stream.Collectors;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** {@code profile_submission} 테이블 접근 저장소 (#80, JEV-156). */
@Repository
public class ProfileSubmissionRepository {

    private final JdbcClient jdbcClient;

    public ProfileSubmissionRepository(JdbcClient jdbcClient) {
        this.jdbcClient = jdbcClient;
    }

    /** API-053 진행 중 제출 건 본문 조회 레코드. */
    public record InProgressSubmission(
            String submissionId,
            ProfileSubmissionStatus status,
            String sha256,
            String markdownContent,
            Instant updatedAt
    ) {
    }

    /** API-053: 구성원의 현재 진행 중({@code SUBMITTED}/{@code REVISION_REQUESTED}) 최신 제출 건을 조회한다. */
    public Optional<InProgressSubmission> findLatestInProgressSubmission(String employeeId) {
        return jdbcClient.sql("""
                SELECT id, status, sha256, markdown_content, updated_at
                FROM profile_submission
                WHERE employee_id = ?
                  AND status IN ('SUBMITTED', 'REVISION_REQUESTED')
                ORDER BY submitted_at DESC, id DESC
                LIMIT 1
                """)
                .param(employeeId)
                .query((rs, rowNum) -> new InProgressSubmission(
                        rs.getString("id"),
                        ProfileSubmissionStatus.valueOf(rs.getString("status")),
                        rs.getString("sha256"),
                        rs.getString("markdown_content"),
                        toInstant(rs.getTimestamp("updated_at"))
                ))
                .optional();
    }

    /** 구성원의 현재 {@code SUBMITTED} 상태 제출 건 ID를 조회한다. */
    public Optional<String> findPendingSubmissionId(String employeeId) {
        return jdbcClient.sql("""
                SELECT id
                FROM profile_submission
                WHERE employee_id = ?
                  AND status = 'SUBMITTED'
                ORDER BY submitted_at DESC, id DESC
                LIMIT 1
                """)
                .param(employeeId)
                .query(String.class)
                .optional();
    }

    /** 구성원의 최신 {@code REVISION_REQUESTED} 상태 제출 건 ID를 조회한다. */
    public Optional<String> findLatestRevisionRequestedSubmissionId(String employeeId) {
        return jdbcClient.sql("""
                SELECT id
                FROM profile_submission
                WHERE employee_id = ?
                  AND status = 'REVISION_REQUESTED'
                ORDER BY submitted_at DESC, id DESC
                LIMIT 1
                """)
                .param(employeeId)
                .query(String.class)
                .optional();
    }

    /** 보완 요청({@code REVISION_REQUESTED}) 건들을 재제출 이력({@code RESUBMITTED})으로 닫는다. */
    public int markRevisionRequestedAsResubmitted(String employeeId) {
        return jdbcClient.sql("""
                UPDATE profile_submission
                SET status = 'RESUBMITTED',
                    updated_at = NOW()
                WHERE employee_id = ?
                  AND status = 'REVISION_REQUESTED'
                """)
                .param(employeeId)
                .update();
    }

    /** 신규 {@code SUBMITTED} 제출 건을 삽입하고 DB 기록 시각({@code submitted_at})을 반환한다. */
    public Instant insertSubmission(
            String submissionId,
            String employeeId,
            long submittedByUserId,
            String previousSubmissionId,
            String markdownContent,
            String sha256
    ) {
        Timestamp submittedAt = jdbcClient.sql("""
                INSERT INTO profile_submission (
                    id, employee_id, submitted_by_user_id, previous_submission_id,
                    markdown_content, sha256, status
                )
                VALUES (?, ?, ?, ?, ?, ?, 'SUBMITTED')
                RETURNING submitted_at
                """)
                .params(
                        submissionId,
                        employeeId,
                        submittedByUserId,
                        previousSubmissionId,
                        markdownContent,
                        sha256
                )
                .query(Timestamp.class)
                .single();
        return submittedAt.toInstant();
    }

    /** API-055: 본인 제출 목록 조회 (최신순, 상태 필터·페이지네이션). */
    public List<ProfileSubmissionListItem> findMySubmissions(
            String employeeId,
            ProfileSubmissionStatus statusFilter,
            int page,
            int size
    ) {
        List<Object> params = new ArrayList<>();
        StringBuilder sql = new StringBuilder("""
                SELECT ps.id AS submission_id,
                       ps.status,
                       ps.revision_reason,
                       ps.level_grant_reason,
                       ps.submitted_at,
                       ps.reviewed_at,
                       ps.profile_file_id,
                       pf.status AS file_status,
                       pj.graph_sync_status
                FROM profile_submission ps
                LEFT JOIN profile_file pf ON pf.id = ps.profile_file_id
                LEFT JOIN LATERAL (
                    SELECT graph_sync_status
                    FROM processing_job
                    WHERE file_id = pf.id
                    ORDER BY attempt DESC
                    LIMIT 1
                ) pj ON TRUE
                WHERE ps.employee_id = ?
                """);
        params.add(employeeId);
        if (statusFilter != null) {
            sql.append("  AND ps.status = ?\n");
            params.add(statusFilter.name());
        }
        sql.append("ORDER BY ps.submitted_at DESC, ps.id DESC\nLIMIT ? OFFSET ?");
        params.add(size);
        params.add((long) page * size);

        return jdbcClient.sql(sql.toString())
                .params(params)
                .query(ProfileSubmissionRepository::mapListItem)
                .list();
    }

    /** API-055: 본인 제출 총 건수 집계. */
    public long countMySubmissions(String employeeId, ProfileSubmissionStatus statusFilter) {
        List<Object> params = new ArrayList<>();
        StringBuilder sql = new StringBuilder("SELECT COUNT(*) FROM profile_submission WHERE employee_id = ?");
        params.add(employeeId);
        if (statusFilter != null) {
            sql.append(" AND status = ?");
            params.add(statusFilter.name());
        }
        Long count = jdbcClient.sql(sql.toString())
                .params(params)
                .query(Long.class)
                .single();
        return count == null ? 0L : count;
    }

    /** API-056: 제출 건 단건 상세 조회. */
    public Optional<ProfileSubmissionDetailResponse> findDetailById(String submissionId) {
        return jdbcClient.sql("""
                SELECT ps.id AS submission_id,
                       ps.employee_id,
                       ps.previous_submission_id,
                       ps.status,
                       ps.revision_reason,
                       ps.level_grant_reason,
                       ps.submitted_at,
                       ps.reviewed_at,
                       ps.profile_file_id,
                       ps.sha256,
                       ps.markdown_content,
                       pf.status AS file_status,
                       pj.graph_sync_status,
                       ru.name AS reviewed_by_name
                FROM profile_submission ps
                LEFT JOIN profile_file pf ON pf.id = ps.profile_file_id
                LEFT JOIN LATERAL (
                    SELECT graph_sync_status
                    FROM processing_job
                    WHERE file_id = pf.id
                    ORDER BY attempt DESC
                    LIMIT 1
                ) pj ON TRUE
                LEFT JOIN users ru ON ru.id = ps.reviewed_by_user_id
                WHERE ps.id = ?
                """)
                .param(submissionId)
                .query(ProfileSubmissionRepository::mapDetail)
                .optional();
    }

    private static ProfileSubmissionListItem mapListItem(ResultSet rs, int rowNum) throws SQLException {
        ProfileSubmissionStatus status = ProfileSubmissionStatus.valueOf(rs.getString("status"));
        Instant reviewedAt = toInstant(rs.getTimestamp("reviewed_at"));
        Instant approvedAt = status == ProfileSubmissionStatus.APPROVED_TO_HR ? reviewedAt : null;

        ProfileFileStatus fileStatus = parseFileStatus(rs.getString("file_status"));
        GraphSyncStatus graphSyncStatus = parseGraphSyncStatus(rs.getString("graph_sync_status"), fileStatus);
        ProfileReflectionStatus reflectionStatus = ProfileReflectionStatus.resolve(status, fileStatus, graphSyncStatus);

        return new ProfileSubmissionListItem(
                rs.getString("submission_id"),
                status,
                rs.getString("revision_reason"),
                rs.getString("level_grant_reason"),
                toInstant(rs.getTimestamp("submitted_at")),
                approvedAt,
                rs.getString("profile_file_id"),
                reflectionStatus
        );
    }

    private static ProfileSubmissionDetailResponse mapDetail(ResultSet rs, int rowNum) throws SQLException {
        ProfileSubmissionStatus status = ProfileSubmissionStatus.valueOf(rs.getString("status"));
        Instant reviewedAt = toInstant(rs.getTimestamp("reviewed_at"));
        Instant approvedAt = status == ProfileSubmissionStatus.APPROVED_TO_HR ? reviewedAt : null;

        ProfileFileStatus fileStatus = parseFileStatus(rs.getString("file_status"));
        GraphSyncStatus graphSyncStatus = parseGraphSyncStatus(rs.getString("graph_sync_status"), fileStatus);
        ProfileReflectionStatus reflectionStatus = ProfileReflectionStatus.resolve(status, fileStatus, graphSyncStatus);

        return new ProfileSubmissionDetailResponse(
                rs.getString("submission_id"),
                rs.getString("employee_id"),
                rs.getString("previous_submission_id"),
                status,
                rs.getString("revision_reason"),
                rs.getString("level_grant_reason"),
                toInstant(rs.getTimestamp("submitted_at")),
                approvedAt,
                rs.getString("profile_file_id"),
                reflectionStatus,
                rs.getString("sha256"),
                rs.getString("markdown_content"),
                fileStatus,
                graphSyncStatus,
                reviewedAt,
                rs.getString("reviewed_by_name")
        );
    }

    private static ProfileFileStatus parseFileStatus(String raw) {
        return raw == null ? null : ProfileFileStatus.valueOf(raw);
    }

    private static GraphSyncStatus parseGraphSyncStatus(String raw, ProfileFileStatus fileStatus) {
        if (raw != null) {
            return GraphSyncStatus.valueOf(raw);
        }
        return fileStatus != null ? GraphSyncStatus.NOT_REQUESTED : null;
    }

    /** API-058: 팀장 검토 상세 조회용 행 프로젝션. */
    public record TeamLeadDetailRow(
            String submissionId,
            String employeeId,
            String employeeName,
            String teamName,
            ProfileSubmissionStatus status,
            String revisionReason,
            String levelGrantReason,
            Instant submittedAt,
            Instant reviewedAt,
            String markdownContent
    ) {
    }

    /** API-059·060: 보완 요청·HR 전송 검토용 제출 행. */
    public record ReviewableSubmission(
            String submissionId,
            String employeeId,
            long submittedByUserId,
            ProfileSubmissionStatus status,
            String markdownContent,
            String sha256
    ) {
    }

    /** API-057: 팀장/HR 검토 대상 제출 목록 조회 (최신순, 상태·직원 필터, 페이지네이션). */
    public List<TeamLeadSubmissionListItem> findReviewSubmissions(
            ProfileAccessScope.Scope scope,
            ProfileSubmissionStatus statusFilter,
            String employeeIdFilter,
            int page,
            int size
    ) {
        if (scope.isEmpty()) {
            return List.of();
        }
        List<Object> params = new ArrayList<>();
        String where = buildReviewWhereClause(scope, statusFilter, employeeIdFilter, params);

        String sql = """
                SELECT ps.id AS submission_id,
                       ps.employee_id,
                       e.display_name AS employee_name,
                       COALESCE(om_team.name, ct.name) AS team_name,
                       ps.status,
                       NOT EXISTS (
                           SELECT 1
                           FROM profile_file pf
                           WHERE pf.employee_id = ps.employee_id
                             AND pf.is_active = TRUE
                       ) AS is_new_profile,
                       ps.submitted_at,
                       ps.reviewed_at
                FROM profile_submission ps
                JOIN employee e ON e.id = ps.employee_id
                LEFT JOIN LATERAL (
                    SELECT t.name
                    FROM organization_membership om
                    JOIN team t ON t.id = om.team_id
                    WHERE om.employee_id = ps.employee_id
                      AND om.is_current = TRUE
                      AND om.is_active = TRUE
                    ORDER BY om.is_primary DESC, om.start_date DESC, om.id DESC
                    LIMIT 1
                ) om_team ON TRUE
                LEFT JOIN team ct ON ct.id = e.current_team_id
                """ + where + """
                ORDER BY ps.submitted_at DESC, ps.id DESC
                LIMIT ? OFFSET ?
                """;
        params.add(size);
        params.add((long) page * size);

        return jdbcClient.sql(sql)
                .params(params)
                .query((rs, rowNum) -> new TeamLeadSubmissionListItem(
                        rs.getString("submission_id"),
                        rs.getString("employee_id"),
                        rs.getString("employee_name"),
                        rs.getString("team_name"),
                        ProfileSubmissionStatus.valueOf(rs.getString("status")),
                        rs.getBoolean("is_new_profile"),
                        toInstant(rs.getTimestamp("submitted_at")),
                        toInstant(rs.getTimestamp("reviewed_at"))
                ))
                .list();
    }

    /** API-057: 팀장/HR 검토 대상 제출 총 건수 집계. */
    public long countReviewSubmissions(
            ProfileAccessScope.Scope scope,
            ProfileSubmissionStatus statusFilter,
            String employeeIdFilter
    ) {
        if (scope.isEmpty()) {
            return 0L;
        }
        List<Object> params = new ArrayList<>();
        String where = buildReviewWhereClause(scope, statusFilter, employeeIdFilter, params);

        Long count = jdbcClient.sql("SELECT COUNT(*) FROM profile_submission ps " + where)
                .params(params)
                .query(Long.class)
                .single();
        return count == null ? 0L : count;
    }

    /** API-058: 팀장/HR 검토용 단건 상세 조회. */
    public Optional<TeamLeadDetailRow> findReviewDetailById(String submissionId) {
        return jdbcClient.sql("""
                SELECT ps.id AS submission_id,
                       ps.employee_id,
                       e.display_name AS employee_name,
                       COALESCE(om_team.name, ct.name) AS team_name,
                       ps.status,
                       ps.revision_reason,
                       ps.level_grant_reason,
                       ps.submitted_at,
                       ps.reviewed_at,
                       ps.markdown_content
                FROM profile_submission ps
                JOIN employee e ON e.id = ps.employee_id
                LEFT JOIN LATERAL (
                    SELECT t.name
                    FROM organization_membership om
                    JOIN team t ON t.id = om.team_id
                    WHERE om.employee_id = ps.employee_id
                      AND om.is_current = TRUE
                      AND om.is_active = TRUE
                    ORDER BY om.is_primary DESC, om.start_date DESC, om.id DESC
                    LIMIT 1
                ) om_team ON TRUE
                LEFT JOIN team ct ON ct.id = e.current_team_id
                WHERE ps.id = ?
                """)
                .param(submissionId)
                .query((rs, rowNum) -> new TeamLeadDetailRow(
                        rs.getString("submission_id"),
                        rs.getString("employee_id"),
                        rs.getString("employee_name"),
                        rs.getString("team_name"),
                        ProfileSubmissionStatus.valueOf(rs.getString("status")),
                        rs.getString("revision_reason"),
                        rs.getString("level_grant_reason"),
                        toInstant(rs.getTimestamp("submitted_at")),
                        toInstant(rs.getTimestamp("reviewed_at")),
                        rs.getString("markdown_content")
                ))
                .optional();
    }

    /** API-059·060: 잠금 전 사전 확인용 제출 조회. */
    public Optional<ReviewableSubmission> findSubmissionForReview(String submissionId) {
        return jdbcClient.sql("""
                SELECT id, employee_id, submitted_by_user_id, status, markdown_content, sha256
                FROM profile_submission
                WHERE id = ?
                """)
                .param(submissionId)
                .query(ProfileSubmissionRepository::mapReviewableSubmission)
                .optional();
    }

    /** API-059·060: 동시 보완요청/HR전송 경합을 막기 위해 제출 행을 {@code FOR UPDATE}로 잠근다. */
    public Optional<ReviewableSubmission> lockSubmissionForUpdate(String submissionId) {
        return jdbcClient.sql("""
                SELECT id, employee_id, submitted_by_user_id, status, markdown_content, sha256
                FROM profile_submission
                WHERE id = ?
                FOR UPDATE
                """)
                .param(submissionId)
                .query(ProfileSubmissionRepository::mapReviewableSubmission)
                .optional();
    }

    /** API-059: 제출 건을 보완 요청({@code REVISION_REQUESTED})으로 전이하고 검토 시각을 반환한다. */
    public Instant markRevisionRequested(String submissionId, String revisionReason, long reviewerUserId) {
        Timestamp reviewedAt = jdbcClient.sql("""
                UPDATE profile_submission
                SET status = 'REVISION_REQUESTED',
                    revision_reason = ?,
                    reviewed_by_user_id = ?,
                    reviewed_at = NOW(),
                    updated_at = NOW()
                WHERE id = ?
                RETURNING reviewed_at
                """)
                .params(revisionReason, reviewerUserId, submissionId)
                .query(Timestamp.class)
                .single();
        return reviewedAt.toInstant();
    }

    /** API-060: 제출 건을 HR 전송 완료({@code APPROVED_TO_HR})로 전이하고 생성된 {@code profile_file}과 연결한다. */
    public void markApprovedToHr(
            String submissionId,
            String levelGrantReason,
            String profileFileId,
            long reviewerUserId,
            Instant approvedAt
    ) {
        Timestamp ts = Timestamp.from(approvedAt);
        jdbcClient.sql("""
                UPDATE profile_submission
                SET status = 'APPROVED_TO_HR',
                    level_grant_reason = ?,
                    profile_file_id = ?,
                    reviewed_by_user_id = ?,
                    reviewed_at = ?,
                    updated_at = ?
                WHERE id = ?
                """)
                .params(levelGrantReason, profileFileId, reviewerUserId, ts, ts, submissionId)
                .update();
    }

    private static String buildReviewWhereClause(
            ProfileAccessScope.Scope scope,
            ProfileSubmissionStatus statusFilter,
            String employeeIdFilter,
            List<Object> params
    ) {
        List<String> conditions = new ArrayList<>();
        if (!scope.unrestricted()) {
            String placeholders = scope.employeeIds().stream()
                    .map(id -> "?")
                    .collect(Collectors.joining(", "));
            conditions.add("ps.employee_id IN (" + placeholders + ")");
            params.addAll(scope.employeeIds());
        }
        if (statusFilter != null) {
            conditions.add("ps.status = ?");
            params.add(statusFilter.name());
        }
        if (employeeIdFilter != null && !employeeIdFilter.isBlank()) {
            conditions.add("ps.employee_id = ?");
            params.add(employeeIdFilter.trim());
        }
        if (conditions.isEmpty()) {
            return "";
        }
        return "WHERE " + String.join(" AND ", conditions) + "\n";
    }

    private static ReviewableSubmission mapReviewableSubmission(ResultSet rs, int rowNum) throws SQLException {
        return new ReviewableSubmission(
                rs.getString("id"),
                rs.getString("employee_id"),
                rs.getLong("submitted_by_user_id"),
                ProfileSubmissionStatus.valueOf(rs.getString("status")),
                rs.getString("markdown_content"),
                rs.getString("sha256")
        );
    }

    private static Instant toInstant(Timestamp timestamp) {
        return timestamp == null ? null : timestamp.toInstant();
    }
}
