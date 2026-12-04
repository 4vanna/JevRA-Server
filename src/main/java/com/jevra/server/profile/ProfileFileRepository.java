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
    public boolean employeeExists(String employeeId) {
        return jdbcClient.sql("SELECT EXISTS (SELECT 1 FROM employee WHERE id = ?)")
                .param(employeeId)
                .query(Boolean.class)
                .single();
    }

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

    /** API-053·058: 구성원의 현재 활성(승인) 경력 파일 원본 조회 참조. */
    public record ActiveFileMarkdownRef(
            String fileId,
            String storagePath,
            String sha256,
            Instant uploadedAt
    ) {
    }

    /** 구성원의 현재 활성({@code is_active = true}) 경력 파일 메타정보를 조회한다. */
    public Optional<ActiveFileMarkdownRef> findActiveFileForMarkdown(String employeeId) {
        return jdbcClient.sql("""
                SELECT id, storage_path, sha256, uploaded_at
                FROM profile_file
                WHERE employee_id = ?
                  AND is_active = TRUE
                LIMIT 1
                """)
                .param(employeeId)
                .query((rs, rowNum) -> new ActiveFileMarkdownRef(
                        rs.getString("id"),
                        rs.getString("storage_path"),
                        rs.getString("sha256"),
                        toInstant(rs.getTimestamp("uploaded_at"))
                ))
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
        return insertProfileFile(
                fileId,
                employeeId,
                inputKind,
                fileName,
                storagePath,
                sha256,
                version,
                status,
                isActive,
                uploadedByUserId,
                null,
                null
        );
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
            long uploadedByUserId,
            String submissionId,
            Instant approvedAt
    ) {
        Timestamp uploadedAt = jdbcClient.sql("""
                INSERT INTO profile_file (
                    id, employee_id, input_kind, file_name, storage_path,
                    sha256, version, status, is_active, uploaded_by,
                    submission_id, approved_at
                )
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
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
                        uploadedByUserId,
                        submissionId,
                        approvedAt == null ? null : Timestamp.from(approvedAt)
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

    /** 비동기 정규화 실행에 필요한 파일·작업 컨텍스트. */
    public record JobExecutionContext(
            String fileId,
            String jobId,
            String employeeId,
            String storagePath,
            int version
    ) {
    }

    /**
     * {@code QUEUED} 상태의 {@code profile_file}과 {@code processing_job}을
     * {@code PROCESSING}/{@code RUNNING}으로 전이하고 실행 컨텍스트를 반환한다.
     *
     * <p>둘 중 하나라도 {@code QUEUED}가 아니면 전이하지 않고 빈 값을 반환한다.
     */
    public Optional<JobExecutionContext> claimQueuedJob(String fileId, String jobId) {
        Optional<JobExecutionContext> fileContext = jdbcClient.sql("""
                UPDATE profile_file
                SET status = 'PROCESSING'
                WHERE id = ?
                  AND status = 'QUEUED'
                RETURNING id, employee_id, storage_path, version
                """)
                .param(fileId)
                .query((rs, rowNum) -> new JobExecutionContext(
                        rs.getString("id"),
                        jobId,
                        rs.getString("employee_id"),
                        rs.getString("storage_path"),
                        rs.getInt("version")
                ))
                .optional();
        if (fileContext.isEmpty()) {
            return Optional.empty();
        }

        int jobUpdated = jdbcClient.sql("""
                UPDATE processing_job
                SET status = 'RUNNING',
                    started_at = NOW()
                WHERE id = ?
                  AND file_id = ?
                  AND status = 'QUEUED'
                """)
                .params(jobId, fileId)
                .update();
        if (jobUpdated == 0) {
            return Optional.empty();
        }
        return fileContext;
    }

    /** 일시적 오류로 같은 잡 안에서 자동 재시도를 수행할 때 {@code auto_retry_count}를 1 증가시킨다. */
    public int incrementAutoRetryCount(String jobId) {
        return jdbcClient.sql("""
                UPDATE processing_job
                SET auto_retry_count = auto_retry_count + 1
                WHERE id = ?
                  AND status = 'RUNNING'
                """)
                .param(jobId)
                .update();
    }

    /**
     * {@code RUNNING} 잡을 {@code SUCCEEDED}로, {@code PROCESSING} 파일을 최종 상태
     * ({@code REVIEW_REQUIRED} 또는 {@code COMPLETED})로 원자적으로 전이한다.
     *
     * <p>{@code COMPLETED}이고 더 최신 활성 버전이 없으면 이전 활성 파일을 비활성화하고 이 파일을 활성화한다.
     *
     * @return 잡과 파일 모두 정상 전이되었으면 {@code true}, 이미 다른 상태로 변경되었으면 {@code false}
     */
    public boolean markJobSucceeded(
            String fileId,
            String jobId,
            String employeeId,
            int version,
            ProfileFileStatus nextStatus,
            String catalogVersion,
            String modelVersion,
            String resultPayloadSha256
    ) {
        int jobUpdated = jdbcClient.sql("""
                UPDATE processing_job
                SET status = 'SUCCEEDED',
                    catalog_version = ?,
                    model_version = ?,
                    result_payload_sha256 = ?,
                    finished_at = NOW()
                WHERE id = ?
                  AND file_id = ?
                  AND status = 'RUNNING'
                """)
                .params(catalogVersion, modelVersion, resultPayloadSha256, jobId, fileId)
                .update();
        if (jobUpdated == 0) {
            return false;
        }

        int fileUpdated;
        if (nextStatus == ProfileFileStatus.COMPLETED) {
            lockEmployee(employeeId);
            boolean newerActiveExists = Boolean.TRUE.equals(jdbcClient.sql("""
                    SELECT EXISTS (
                        SELECT 1
                        FROM profile_file
                        WHERE employee_id = ?
                          AND is_active = TRUE
                          AND version > ?
                    )
                    """)
                    .params(employeeId, version)
                    .query(Boolean.class)
                    .single());
            if (!newerActiveExists) {
                jdbcClient.sql("""
                        UPDATE profile_file
                        SET is_active = FALSE
                        WHERE employee_id = ?
                          AND is_active = TRUE
                          AND id <> ?
                        """)
                        .params(employeeId, fileId)
                        .update();
                fileUpdated = jdbcClient.sql("""
                        UPDATE profile_file
                        SET status = 'COMPLETED',
                            is_active = TRUE
                        WHERE id = ?
                          AND status = 'PROCESSING'
                        """)
                        .param(fileId)
                        .update();
            } else {
                fileUpdated = jdbcClient.sql("""
                        UPDATE profile_file
                        SET status = 'COMPLETED'
                        WHERE id = ?
                          AND status = 'PROCESSING'
                        """)
                        .param(fileId)
                        .update();
            }
        } else {
            fileUpdated = jdbcClient.sql("""
                    UPDATE profile_file
                    SET status = ?
                    WHERE id = ?
                      AND status = 'PROCESSING'
                    """)
                    .params(nextStatus.name(), fileId)
                    .update();
        }
        return fileUpdated > 0;
    }

    /** {@code QUEUED}/{@code RUNNING} 잡과 연결된 파일을 {@code FAILED}로 전이하고 실패 정보를 기록한다. */
    public boolean markJobFailed(
            String fileId,
            String jobId,
            String failureStage,
            String failureCode,
            String failureMessage,
            boolean failureRetryable
    ) {
        int jobUpdated = jdbcClient.sql("""
                UPDATE processing_job
                SET status = 'FAILED',
                    failure_stage = ?,
                    failure_code = ?,
                    failure_message = ?,
                    failure_retryable = ?,
                    finished_at = NOW()
                WHERE id = ?
                  AND file_id = ?
                  AND status IN ('QUEUED', 'RUNNING')
                """)
                .params(failureStage, failureCode, failureMessage, failureRetryable, jobId, fileId)
                .update();
        if (jobUpdated == 0) {
            return false;
        }

        jdbcClient.sql("""
                UPDATE profile_file
                SET status = 'FAILED'
                WHERE id = ?
                  AND status IN ('QUEUED', 'PROCESSING')
                """)
                .param(fileId)
                .update();
        return true;
    }

    /** 재등록 대상 대기 작업 식별자. */
    public record QueuedJobRef(String fileId, String jobId) {
    }

    /**
     * 마감 시각({@code deadline_at})이 지난 {@code QUEUED}/{@code RUNNING} 작업과 연결된 파일을
     * {@code FAILED}(재시도 가능)로 정리한다.
     *
     * @return 정리된 작업 수
     */
    public int failExpiredJobs(String failureCode, String failureMessage) {
        List<String> affectedFileIds = jdbcClient.sql("""
                UPDATE processing_job
                SET status = 'FAILED',
                    failure_stage = NULL,
                    failure_code = ?,
                    failure_message = ?,
                    failure_retryable = TRUE,
                    finished_at = NOW()
                WHERE status IN ('QUEUED', 'RUNNING')
                  AND deadline_at <= NOW()
                RETURNING file_id
                """)
                .params(failureCode, failureMessage)
                .query(String.class)
                .list();
        if (affectedFileIds.isEmpty()) {
            return 0;
        }

        List<String> distinctFileIds = affectedFileIds.stream().distinct().toList();
        String placeholders = distinctFileIds.stream().map(id -> "?").collect(Collectors.joining(", "));
        jdbcClient.sql("""
                UPDATE profile_file pf
                SET status = 'FAILED'
                WHERE pf.id IN (""" + placeholders + """
                )
                  AND pf.status IN ('QUEUED', 'PROCESSING')
                  AND NOT EXISTS (
                      SELECT 1
                      FROM processing_job pj
                      WHERE pj.file_id = pf.id
                        AND pj.status IN ('QUEUED', 'RUNNING')
                  )
                """)
                .params(distinctFileIds)
                .update();
        return affectedFileIds.size();
    }

    /**
     * 마감 시각({@code deadline_at})이 남아 있는 {@code QUEUED} 작업 목록을 오래된 순으로 조회한다.
     * 서버 재시작·배포 직후 메모리 대기열에서 유실된 대기 작업을 재등록하는 데 사용한다.
     */
    public List<QueuedJobRef> findUnexpiredQueuedJobs() {
        return jdbcClient.sql("""
                SELECT pj.file_id, pj.id AS job_id
                FROM processing_job pj
                JOIN profile_file pf ON pf.id = pj.file_id
                WHERE pj.status = 'QUEUED'
                  AND pj.deadline_at > NOW()
                  AND pf.status = 'QUEUED'
                ORDER BY pf.uploaded_at ASC, pj.id ASC
                """)
                .query((rs, rowNum) -> new QueuedJobRef(rs.getString("file_id"), rs.getString("job_id")))
                .list();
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
                       pf.submission_id,
                       pf.employee_id,
                       pf.file_name,
                       pf.version,
                       pf.status,
                       pf.is_active,
                       pf.uploaded_at,
                       pf.approved_at,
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

    /** 파일 존재 여부 및 소유 구성원 확인용 최소 프로젝션. */
    public record FileOwnerRef(String fileId, String employeeId) {
    }

    /** 재처리 요청 시 잠금 조회용 파일 정보. */
    public record ReprocessableFile(
            String fileId,
            String employeeId,
            ProfileFileInputKind inputKind,
            String storagePath,
            String sha256,
            ProfileFileStatus status
    ) {
    }

    public Optional<FileOwnerRef> findFileOwner(String fileId) {
        return jdbcClient.sql("SELECT id, employee_id FROM profile_file WHERE id = ?")
                .param(fileId)
                .query((rs, rowNum) -> new FileOwnerRef(rs.getString("id"), rs.getString("employee_id")))
                .optional();
    }

    /** 재처리 동시 요청을 직렬화하기 위해 대상 {@code profile_file} 행을 {@code FOR UPDATE}로 잠근다. */
    public Optional<ReprocessableFile> lockFileForReprocessing(String fileId) {
        return jdbcClient.sql("""
                SELECT id, employee_id, input_kind, storage_path, sha256, status
                FROM profile_file
                WHERE id = ?
                FOR UPDATE
                """)
                .param(fileId)
                .query((rs, rowNum) -> new ReprocessableFile(
                        rs.getString("id"),
                        rs.getString("employee_id"),
                        ProfileFileInputKind.valueOf(rs.getString("input_kind")),
                        rs.getString("storage_path"),
                        rs.getString("sha256"),
                        ProfileFileStatus.valueOf(rs.getString("status"))
                ))
                .optional();
    }

    /** 최신 처리 작업의 상태 및 재시도 가능 여부. */
    public record LatestJobRetryInfo(
            String jobId,
            ProcessingJobStatus status,
            Boolean failureRetryable
    ) {
    }

    /** 파일에 현재 진행 중({@code QUEUED}/{@code RUNNING})인 처리 잡 ID가 있으면 반환한다. */
    public Optional<String> findActiveJobId(String fileId) {
        return jdbcClient.sql("""
                SELECT id
                FROM processing_job
                WHERE file_id = ?
                  AND status IN ('QUEUED', 'RUNNING')
                ORDER BY attempt DESC
                LIMIT 1
                """)
                .param(fileId)
                .query(String.class)
                .optional();
    }

    /** 파일의 가장 최근 {@code processing_job} 상태와 재시도 가능 여부를 조회한다. */
    public Optional<LatestJobRetryInfo> findLatestJobRetryInfo(String fileId) {
        return jdbcClient.sql("""
                SELECT id, status, failure_retryable
                FROM processing_job
                WHERE file_id = ?
                ORDER BY attempt DESC
                LIMIT 1
                """)
                .param(fileId)
                .query((rs, rowNum) -> new LatestJobRetryInfo(
                        rs.getString("id"),
                        ProcessingJobStatus.valueOf(rs.getString("status")),
                        rs.getObject("failure_retryable", Boolean.class)
                ))
                .optional();
    }

    public int nextAttempt(String fileId) {
        Integer next = jdbcClient.sql("""
                SELECT COALESCE(MAX(attempt), 0) + 1
                FROM processing_job
                WHERE file_id = ?
                """)
                .param(fileId)
                .query(Integer.class)
                .single();
        return next == null ? 1 : next;
    }

    /**
     * 재처리 요청 시 파일 상태를 {@code QUEUED}로 되돌리고 새 {@code processing_job}을 생성한다.
     *
     * @return 생성된 잡의 {@code deadline_at}
     */
    public Instant requeueFileAndInsertJob(String fileId, String jobId, int attempt) {
        jdbcClient.sql("""
                UPDATE profile_file
                SET status = 'QUEUED'
                WHERE id = ?
                """)
                .param(fileId)
                .update();

        Timestamp deadlineAt = jdbcClient.sql("""
                INSERT INTO processing_job (
                    id, file_id, attempt, auto_retry_count, status,
                    graph_sync_status, deadline_at
                )
                VALUES (?, ?, ?, 0, 'QUEUED', 'NOT_REQUESTED', NOW() + INTERVAL '15 minutes')
                RETURNING deadline_at
                """)
                .params(jobId, fileId, attempt)
                .query(Timestamp.class)
                .single();
        return deadlineAt.toInstant();
    }

    public Optional<ProfileFileDetailResponse> findDetailById(String fileId) {
        return jdbcClient.sql("""
                SELECT pf.id AS file_id,
                       pf.submission_id,
                       pf.employee_id,
                       pf.file_name,
                       pf.version,
                       pf.status,
                       pf.is_active,
                       pf.uploaded_at,
                       pf.approved_at,
                       pj.id AS latest_job_id,
                       COALESCE(pj.graph_sync_status, 'NOT_REQUESTED') AS graph_sync_status,
                       COALESCE(pj.auto_retry_count, 0) AS auto_retry_count,
                       pj.failure_stage,
                       pj.failure_code,
                       pj.failure_message,
                       pj.failure_retryable,
                       pj.started_at,
                       pj.finished_at,
                       COALESCE(ds.auto_confirmed, 0) AS auto_confirmed,
                       COALESCE(ds.review_required, 0) AS review_required,
                       COALESCE(ds.hr_confirmed, 0) AS hr_confirmed,
                       COALESCE(ds.excluded, 0) AS excluded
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
                LEFT JOIN LATERAL (
                    SELECT COUNT(*) FILTER (WHERE dl.status = 'AUTO_CONFIRMED') AS auto_confirmed,
                           COUNT(*) FILTER (WHERE dl.status = 'REVIEW_REQUIRED') AS review_required,
                           COUNT(*) FILTER (WHERE dl.status = 'HR_CONFIRMED') AS hr_confirmed,
                           COUNT(*) FILTER (WHERE dl.status = 'EXCLUDED') AS excluded
                    FROM source_row sr
                    JOIN decision_log dl
                      ON dl.source_row_id = sr.id
                     AND dl.is_latest = TRUE
                    WHERE sr.file_id = pf.id
                ) ds ON TRUE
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
                rs.getString("submission_id"),
                rs.getString("employee_id"),
                rs.getString("file_name"),
                rs.getInt("version"),
                ProfileFileStatus.valueOf(rs.getString("status")),
                rs.getBoolean("is_active"),
                rs.getString("latest_job_id"),
                GraphSyncStatus.valueOf(rs.getString("graph_sync_status")),
                rs.getInt("auto_retry_count"),
                toInstant(rs.getTimestamp("uploaded_at")),
                toInstant(rs.getTimestamp("approved_at"))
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
                rs.getString("submission_id"),
                rs.getString("employee_id"),
                rs.getString("file_name"),
                rs.getInt("version"),
                ProfileFileStatus.valueOf(rs.getString("status")),
                rs.getBoolean("is_active"),
                rs.getString("latest_job_id"),
                rs.getInt("auto_retry_count"),
                toInstant(rs.getTimestamp("uploaded_at")),
                toInstant(rs.getTimestamp("approved_at")),
                new ProfileFileDetailResponse.DecisionSummary(
                        rs.getLong("auto_confirmed"),
                        rs.getLong("review_required"),
                        rs.getLong("hr_confirmed"),
                        rs.getLong("excluded")
                ),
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
