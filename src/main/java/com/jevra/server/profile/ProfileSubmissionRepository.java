package com.jevra.server.profile;

import com.jevra.server.profile.dto.ProfileSubmissionDetailResponse;
import com.jevra.server.profile.dto.ProfileSubmissionListItem;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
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

    private static Instant toInstant(Timestamp timestamp) {
        return timestamp == null ? null : timestamp.toInstant();
    }
}
