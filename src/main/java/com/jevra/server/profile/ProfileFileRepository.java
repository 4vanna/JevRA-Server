package com.jevra.server.profile;

import com.jevra.server.profile.dto.ProfileFileDetailResponse;
import com.jevra.server.profile.dto.ProfileFileListItem;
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

/** {@code profile_file} · {@code processing_job} 테이블 접근 저장소. */
@Repository
public class ProfileFileRepository {

    private final JdbcClient jdbcClient;

    public ProfileFileRepository(JdbcClient jdbcClient) {
        this.jdbcClient = jdbcClient;
    }

    /**
     * 업로드 대상으로 알려진 구성원인지: {@code employee}에 있거나, 그 ID로 연결된 계정({@code users.employee_id})이 있다.
     * 둘 다 아니면 오타일 가능성이 높으므로 업로드를 막는다.
     */
    public boolean isKnownEmployee(String employeeId) {
        Boolean known = jdbcClient.sql("""
                SELECT EXISTS (SELECT 1 FROM employee WHERE id = ?)
                    OR EXISTS (SELECT 1 FROM users WHERE employee_id = ?)
                """)
                .params(employeeId, employeeId)
                .query(Boolean.class)
                .single();
        return Boolean.TRUE.equals(known);
    }

    /**
     * 대상 {@code employee} 행이 아직 없으면, 그 ID로 연결된 계정이 있을 때만 생성한다
     * (직원 명단 적재 전, 회원가입만 된 구성원 업로드 지원). 표시명은 계정 이름을 쓴다.
     *
     * @return 직원 행이 있거나 새로 만들었으면 {@code true}, 명단에도 계정에도 없으면 {@code false}
     */
    public boolean ensureEmployeeExists(String employeeId) {
        int created = jdbcClient.sql("""
                INSERT INTO employee (id, display_name)
                SELECT u.employee_id, COALESCE(NULLIF(btrim(u.name), ''), u.employee_id)
                FROM users u
                WHERE u.employee_id = ?
                ORDER BY u.id
                LIMIT 1
                ON CONFLICT (id) DO NOTHING
                """)
                .param(employeeId)
                .update();
        if (created > 0) {
            return true;
        }
        return Boolean.TRUE.equals(jdbcClient.sql("SELECT EXISTS (SELECT 1 FROM employee WHERE id = ?)")
                .param(employeeId)
                .query(Boolean.class)
                .single());
    }

    /** 동일 구성원의 버전 증가(max+1)와 중복 업로드 경합을 직렬화하기 위해 직원 행을 잠근다. */
    public void lockEmployee(String employeeId) {
        jdbcClient.sql("SELECT id FROM employee WHERE id = ? FOR UPDATE")
                .param(employeeId)
                .query(String.class)
                .optional();
    }

    /** 실패(FAILED)하지 않은 동일 구성원·동일 SHA-256 파일이 있으면 그 ID를 반환한다. */
    public Optional<String> findNonFailedDuplicateFileId(String employeeId, String sha256) {
        return jdbcClient.sql("""
                SELECT id
                FROM profile_file
                WHERE employee_id = ?
                  AND sha256 = ?
                  AND status <> 'FAILED'
                LIMIT 1
                """)
                .params(employeeId, sha256)
                .query(String.class)
                .optional();
    }

    public int nextVersion(String employeeId) {
        Integer next = jdbcClient.sql("""
                SELECT COALESCE(MAX(version), 0) + 1
                FROM profile_file
                WHERE employee_id = ?
                """)
                .param(employeeId)
                .query(Integer.class)
                .single();
        return next == null ? 1 : next;
    }

    public Instant insertProfileFile(
            String fileId,
            String employeeId,
            ProfileFileInputKind inputKind,
            String fileName,
            String storagePath,
            String sha256,
            int version,
            ProfileFileStatus status,
            boolean isActive,
            long uploadedByUserId
    ) {
        Timestamp uploadedAt = jdbcClient.sql("""
                INSERT INTO profile_file (
                    id, employee_id, input_kind, file_name, storage_path,
                    sha256, version, status, is_active, uploaded_by
                )
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                RETURNING uploaded_at
                """)
                .params(
                        fileId,
                        employeeId,
                        inputKind.name(),
                        fileName,
                        storagePath,
                        sha256,
                        version,
                        status.name(),
                        isActive,
                        uploadedByUserId
                )
                .query(Timestamp.class)
                .single();
        return uploadedAt.toInstant();
    }

    public void insertProcessingJob(
            String jobId,
            String fileId,
            int attempt,
            ProcessingJobStatus status,
            GraphSyncStatus graphSyncStatus
    ) {
        jdbcClient.sql("""
                INSERT INTO processing_job (
                    id, file_id, attempt, auto_retry_count, status,
                    graph_sync_status, deadline_at
                )
                VALUES (?, ?, ?, 0, ?, ?, NOW() + INTERVAL '15 minutes')
                """)
                .params(jobId, fileId, attempt, status.name(), graphSyncStatus.name())
                .update();
    }

    public List<ProfileFileListItem> findFiles(
            ProfileAccessScope.Scope scope,
            String employeeIdFilter,
            ProfileFileStatus statusFilter,
            int page,
            int size
    ) {
        if (scope.isEmpty()) {
            return List.of();
        }
        List<Object> params = new ArrayList<>();
        String where = buildWhereClause(scope, employeeIdFilter, statusFilter, params);

        String sql = """
                SELECT pf.id AS file_id,
                       pf.employee_id,
                       pf.file_name,
                       pf.version,
                       pf.status,
                       pf.is_active,
                       pf.uploaded_at,
                       pj.id AS latest_job_id,
                       COALESCE(pj.graph_sync_status, 'NOT_REQUESTED') AS graph_sync_status,
                       COALESCE(pj.auto_retry_count, 0) AS auto_retry_count
                FROM profile_file pf
                LEFT JOIN LATERAL (
                    SELECT id, graph_sync_status, auto_retry_count
                    FROM processing_job
                    WHERE file_id = pf.id
                    ORDER BY attempt DESC
                    LIMIT 1
                ) pj ON TRUE
                """ + where + """
                ORDER BY pf.uploaded_at DESC, pf.id DESC
                LIMIT ? OFFSET ?
                """;
        params.add(size);
        params.add((long) page * size);

        return jdbcClient.sql(sql)
                .params(params)
                .query(ProfileFileRepository::mapListItem)
                .list();
    }

    public long countFiles(
            ProfileAccessScope.Scope scope,
            String employeeIdFilter,
            ProfileFileStatus statusFilter
    ) {
        if (scope.isEmpty()) {
            return 0L;
        }
        List<Object> params = new ArrayList<>();
        String where = buildWhereClause(scope, employeeIdFilter, statusFilter, params);

        Long count = jdbcClient.sql("SELECT COUNT(*) FROM profile_file pf " + where)
                .params(params)
                .query(Long.class)
                .single();
        return count == null ? 0L : count;
    }

    public Optional<ProfileFileDetailResponse> findDetailById(String fileId) {
        return jdbcClient.sql("""
                SELECT pf.id AS file_id,
                       pf.employee_id,
                       pf.file_name,
                       pf.version,
                       pf.status,
                       pf.is_active,
                       pf.uploaded_at,
                       pj.id AS latest_job_id,
                       COALESCE(pj.graph_sync_status, 'NOT_REQUESTED') AS graph_sync_status,
                       COALESCE(pj.auto_retry_count, 0) AS auto_retry_count,
                       pj.failure_stage,
                       pj.failure_code,
                       pj.failure_message,
                       pj.failure_retryable,
                       pj.started_at,
                       pj.finished_at
                FROM profile_file pf
                LEFT JOIN LATERAL (
                    SELECT id, graph_sync_status, auto_retry_count,
                           failure_stage, failure_code, failure_message, failure_retryable,
                           started_at, finished_at
                    FROM processing_job
                    WHERE file_id = pf.id
                    ORDER BY attempt DESC
                    LIMIT 1
                ) pj ON TRUE
                WHERE pf.id = ?
                """)
                .param(fileId)
                .query(ProfileFileRepository::mapDetail)
                .optional();
    }

    private static String buildWhereClause(
            ProfileAccessScope.Scope scope,
            String employeeIdFilter,
            ProfileFileStatus statusFilter,
            List<Object> params
    ) {
        List<String> conditions = new ArrayList<>();
        if (!scope.unrestricted()) {
            String placeholders = scope.employeeIds().stream()
                    .map(id -> "?")
                    .collect(Collectors.joining(", "));
            conditions.add("pf.employee_id IN (" + placeholders + ")");
            params.addAll(scope.employeeIds());
        }
        if (employeeIdFilter != null && !employeeIdFilter.isBlank()) {
            conditions.add("pf.employee_id = ?");
            params.add(employeeIdFilter.trim());
        }
        if (statusFilter != null) {
            conditions.add("pf.status = ?");
            params.add(statusFilter.name());
        }
        if (conditions.isEmpty()) {
            return "";
        }
        return "WHERE " + String.join(" AND ", conditions) + "\n";
    }

    private static ProfileFileListItem mapListItem(ResultSet rs, int rowNum) throws SQLException {
        return new ProfileFileListItem(
                rs.getString("file_id"),
                rs.getString("employee_id"),
                rs.getString("file_name"),
                rs.getInt("version"),
                ProfileFileStatus.valueOf(rs.getString("status")),
                rs.getBoolean("is_active"),
                rs.getString("latest_job_id"),
                GraphSyncStatus.valueOf(rs.getString("graph_sync_status")),
                rs.getInt("auto_retry_count"),
                toInstant(rs.getTimestamp("uploaded_at"))
        );
    }

    private static ProfileFileDetailResponse mapDetail(ResultSet rs, int rowNum) throws SQLException {
        Instant finishedAt = toInstant(rs.getTimestamp("finished_at"));
        Instant startedAt = toInstant(rs.getTimestamp("started_at"));
        Instant graphUpdatedAt = finishedAt != null ? finishedAt : startedAt;

        String failureStage = rs.getString("failure_stage");
        String failureCode = rs.getString("failure_code");
        String failureMessage = rs.getString("failure_message");
        Boolean failureRetryable = rs.getObject("failure_retryable", Boolean.class);
        ProfileFileDetailResponse.FailureInfo failure =
                (failureStage != null || failureCode != null || failureMessage != null)
                        ? new ProfileFileDetailResponse.FailureInfo(
                                failureStage, failureCode, failureMessage, failureRetryable
                        )
                        : null;

        return new ProfileFileDetailResponse(
                rs.getString("file_id"),
                rs.getString("employee_id"),
                rs.getString("file_name"),
                rs.getInt("version"),
                ProfileFileStatus.valueOf(rs.getString("status")),
                rs.getBoolean("is_active"),
                rs.getString("latest_job_id"),
                rs.getInt("auto_retry_count"),
                toInstant(rs.getTimestamp("uploaded_at")),
                // decision_log 테이블은 후속 이슈(#64)에서 생성되므로 현재는 0으로 반환한다.
                ProfileFileDetailResponse.DecisionSummary.empty(),
                new ProfileFileDetailResponse.GraphSyncInfo(
                        GraphSyncStatus.valueOf(rs.getString("graph_sync_status")),
                        graphUpdatedAt
                ),
                failure
        );
    }

    private static Instant toInstant(Timestamp timestamp) {
        return timestamp == null ? null : timestamp.toInstant();
    }
}
