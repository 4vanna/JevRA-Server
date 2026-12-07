package com.jevra.server.review;

import com.jevra.server.profile.GraphSyncStatus;
import com.jevra.server.profile.ProfileFileException;
import com.jevra.server.profile.ProfileFileStatus;
import com.jevra.server.review.dto.GraphSyncRetryResponse;
import com.jevra.server.review.dto.GraphSyncStatusResponse;
import jakarta.annotation.PreDestroy;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 경력 파일 Neo4j 그래프 반영 상태 조회(API-025) 및 실패 단독 재시도(API-026) 서비스 (#107, JEV-167).
 *
 * <p>재시도는 AI 재파싱 없이 확정된 PostgreSQL 경력 테이블에서 {@link ConfirmedCareerHook}만
 * 별도 스레드 풀로 다시 호출한다.
 */
@Service
public class ProfileGraphSyncService {

    private static final Logger log = LoggerFactory.getLogger(ProfileGraphSyncService.class);
    private static final int EXECUTOR_POOL_SIZE = 2;
    private static final int EXECUTOR_QUEUE_CAPACITY = 64;

    private final JdbcClient jdbcClient;
    private final TransactionTemplate transactionTemplate;
    private final ConfirmedCareerProjector careerProjector;
    private final ConfirmedCareerHook confirmedCareerHook;
    private final ExecutorService executor;
    /** 이 서버가 뜬 시각. 이보다 먼저 멈춘 그래프 반영만 기동 시 다시 실행한다. */
    private final Instant startedAt = Instant.now();

    public ProfileGraphSyncService(
            JdbcClient jdbcClient,
            TransactionTemplate transactionTemplate,
            ConfirmedCareerProjector careerProjector,
            ConfirmedCareerHook confirmedCareerHook
    ) {
        this.jdbcClient = jdbcClient;
        this.transactionTemplate = transactionTemplate;
        this.careerProjector = careerProjector;
        this.confirmedCareerHook = confirmedCareerHook;
        this.executor = createBoundedExecutor();
    }

    /** API-025: 경력 파일의 최신 {@code processing_job} 기준 그래프 반영 상태·갱신 시각·오류 조회. */
    @Transactional(readOnly = true)
    public GraphSyncStatusResponse getGraphSyncStatus(String fileId) {
        return jdbcClient.sql("""
                SELECT pf.id AS file_id,
                       pj.graph_sync_status,
                       COALESCE(pj.graph_sync_updated_at, pj.finished_at, pj.started_at, pf.uploaded_at) AS updated_at,
                       pj.graph_sync_error
                FROM profile_file pf
                LEFT JOIN LATERAL (
                    SELECT graph_sync_status, graph_sync_updated_at, finished_at, started_at, graph_sync_error
                    FROM processing_job
                    WHERE file_id = pf.id
                    ORDER BY attempt DESC
                    LIMIT 1
                ) pj ON TRUE
                WHERE pf.id = ?
                """)
                .param(fileId)
                .query((rs, rowNum) -> {
                    String rawStatus = rs.getString("graph_sync_status");
                    GraphSyncStatus status = rawStatus == null
                            ? GraphSyncStatus.NOT_REQUESTED
                            : GraphSyncStatus.valueOf(rawStatus);
                    Timestamp updatedAtTs = rs.getTimestamp("updated_at");
                    Instant updatedAt = updatedAtTs == null ? null : updatedAtTs.toInstant();
                    String errorMessage = status == GraphSyncStatus.FAILED
                            ? rs.getString("graph_sync_error")
                            : null;
                    return new GraphSyncStatusResponse(
                            rs.getString("file_id"),
                            status,
                            updatedAt,
                            errorMessage
                    );
                })
                .optional()
                .orElseThrow(() -> ProfileFileException.notFound(fileId));
    }

    /**
     * AI 재파싱 없이 확정 완료(COMPLETED)된 활성 경력 파일의 RDB 경력 테이블을 재투영하고
     * 커밋 후 Neo4j 그래프 동기화를 즉시 수행한다.
     */
    public GraphSyncStatusResponse reprojectConfirmedFile(String fileId) {
        ConfirmedCareerHook.ConfirmedCareerEvent event = transactionTemplate.execute(tx -> {
            String employeeId = jdbcClient.sql("SELECT employee_id FROM profile_file WHERE id = ?")
                    .param(fileId)
                    .query(String.class)
                    .optional()
                    .orElseThrow(() -> ProfileFileException.notFound(fileId));

            jdbcClient.sql("SELECT id FROM employee WHERE id = ? FOR UPDATE")
                    .param(employeeId)
                    .query(String.class)
                    .optional();

            LockedProfileFile file = jdbcClient.sql("""
                    SELECT id, employee_id, status, is_active
                    FROM profile_file
                    WHERE id = ?
                    FOR UPDATE
                    """)
                    .param(fileId)
                    .query((rs, rowNum) -> new LockedProfileFile(
                            rs.getString("id"),
                            rs.getString("employee_id"),
                            ProfileFileStatus.valueOf(rs.getString("status")),
                            rs.getBoolean("is_active")
                    ))
                    .optional()
                    .orElseThrow(() -> ProfileFileException.notFound(fileId));

            if (file.status() != ProfileFileStatus.COMPLETED) {
                throw ProfileFileException.graphSyncConflict(
                        fileId,
                        null,
                        "확정 완료(COMPLETED) 상태의 경력 파일만 재투영할 수 있습니다. 현재 상태: " + file.status()
                );
            }
            if (!file.isActive()) {
                throw ProfileFileException.graphSyncConflict(
                        fileId,
                        null,
                        "현재 활성 상태가 아닌 경력 파일은 재투영할 수 없습니다."
                );
            }

            return careerProjector.projectAndCompleteIfReady(fileId).orElse(null);
        });

        if (event != null) {
            try {
                confirmedCareerHook.onCareerConfirmed(event);
            } catch (RuntimeException e) {
                log.warn("재투영 후 Neo4j 그래프 동기화 실패 — PostgreSQL 재투영은 유지됨 (fileId={}, employeeId={}, reason={})",
                        event.fileId(), event.employeeId(), e.getMessage());
            }
        }
        return getGraphSyncStatus(fileId);
    }

    /**
     * API-026: 확정 완료된 활성 경력 파일의 그래프 반영 실패를 AI 재파싱 없이 단독 재시도한다.
     *
     * <p>잠금 순서는 기존 서비스와 동일하게 {@code employee -> profile_file -> processing_job} 순서를 유지한다.
     */
    public GraphSyncRetryResponse retryGraphSync(String fileId) {
        ConfirmedCareerHook.ConfirmedCareerEvent event = transactionTemplate.execute(tx -> {
            String employeeId = jdbcClient.sql("SELECT employee_id FROM profile_file WHERE id = ?")
                    .param(fileId)
                    .query(String.class)
                    .optional()
                    .orElseThrow(() -> ProfileFileException.notFound(fileId));

            jdbcClient.sql("SELECT id FROM employee WHERE id = ? FOR UPDATE")
                    .param(employeeId)
                    .query(String.class)
                    .optional();

            LockedProfileFile file = jdbcClient.sql("""
                    SELECT id, employee_id, status, is_active
                    FROM profile_file
                    WHERE id = ?
                    FOR UPDATE
                    """)
                    .param(fileId)
                    .query((rs, rowNum) -> new LockedProfileFile(
                            rs.getString("id"),
                            rs.getString("employee_id"),
                            ProfileFileStatus.valueOf(rs.getString("status")),
                            rs.getBoolean("is_active")
                    ))
                    .optional()
                    .orElseThrow(() -> ProfileFileException.notFound(fileId));

            if (file.status() != ProfileFileStatus.COMPLETED) {
                throw ProfileFileException.graphSyncConflict(
                        fileId,
                        null,
                        "확정 완료(COMPLETED) 상태의 경력 파일만 그래프 반영을 재시도할 수 있습니다. 현재 상태: " + file.status()
                );
            }
            if (!file.isActive()) {
                throw ProfileFileException.graphSyncConflict(
                        fileId,
                        null,
                        "현재 활성 상태가 아닌 경력 파일은 그래프 반영을 재시도할 수 없습니다."
                );
            }

            LockedLatestJob latestJob = jdbcClient.sql("""
                    SELECT id, graph_sync_status, graph_target_revision
                    FROM processing_job
                    WHERE file_id = ?
                    ORDER BY attempt DESC
                    LIMIT 1
                    FOR UPDATE
                    """)
                    .param(fileId)
                    .query((rs, rowNum) -> new LockedLatestJob(
                            rs.getString("id"),
                            GraphSyncStatus.valueOf(rs.getString("graph_sync_status")),
                            rs.getInt("graph_target_revision")
                    ))
                    .optional()
                    .orElseThrow(() -> ProfileFileException.graphSyncConflict(
                            fileId,
                            GraphSyncStatus.NOT_REQUESTED,
                            "처리 작업 이력이 없어 그래프 반영을 재시도할 수 없습니다."
                    ));

            // 실패 재시도 API이므로 반영에 실패한 작업만 다시 시도한다 (요청 전·대기·진행·완료·대체는 409).
            GraphSyncStatus current = latestJob.graphSyncStatus();
            if (current != GraphSyncStatus.FAILED) {
                throw ProfileFileException.graphSyncConflict(
                        fileId,
                        current,
                        "그래프 반영에 실패(FAILED)한 경력 파일만 재시도할 수 있습니다. 현재 상태: " + current
                );
            }

            Integer nextRevision = jdbcClient.sql("""
                    UPDATE processing_job
                    SET graph_sync_status = 'PENDING',
                        graph_target_revision = graph_target_revision + 1,
                        graph_sync_error = NULL,
                        graph_sync_updated_at = NOW()
                    WHERE id = ?
                    RETURNING graph_target_revision
                    """)
                    .param(latestJob.jobId())
                    .query(Integer.class)
                    .single();

            return new ConfirmedCareerHook.ConfirmedCareerEvent(
                    file.fileId(),
                    file.employeeId(),
                    latestJob.jobId(),
                    nextRevision == null ? latestJob.targetRevision() + 1 : nextRevision
            );
        });

        if (event == null) {
            throw new IllegalStateException("그래프 반영 재시도 이벤트 생성 결과가 비어 있습니다.");
        }

        enqueueRetry(event);
        return new GraphSyncRetryResponse(fileId, GraphSyncStatus.PENDING);
    }

    /**
     * 서버 기동 시 이전 실행에서 끝나지 못한 그래프 반영을 다시 대기열에 올린다.
     *
     * <p>재시도 대기열은 메모리에 있어 서버가 재시작되면 작업이 사라지고 상태만 {@code PENDING}·{@code RUNNING}으로
     * 남는다. 그대로 두면 재시도 API도 409로 막히므로, 활성 확정 파일의 최신 작업 중 이 서버가 뜨기 전에 멈춘 것을
     * 다시 실행한다. 대기열이 가득 차면 {@code FAILED}로 남겨 재시도 API로 다시 시도할 수 있게 한다.
     */
    @EventListener(ApplicationReadyEvent.class)
    public void onApplicationReady() {
        List<ConfirmedCareerHook.ConfirmedCareerEvent> interrupted = findInterruptedSyncs();
        if (!interrupted.isEmpty()) {
            log.warn("서버 기동 시 끝나지 못한 그래프 반영 {}건을 다시 대기열에 올립니다.", interrupted.size());
        }
        interrupted.forEach(this::enqueueRetry);
    }

    /** 활성 확정 파일의 최신 작업 중 이 서버가 뜨기 전부터 {@code PENDING}·{@code RUNNING}에 머문 그래프 반영. */
    List<ConfirmedCareerHook.ConfirmedCareerEvent> findInterruptedSyncs() {
        return jdbcClient.sql("""
                SELECT pf.id AS file_id, pf.employee_id, pj.id AS job_id, pj.graph_target_revision
                FROM profile_file pf
                JOIN LATERAL (
                    SELECT id, graph_sync_status, graph_sync_updated_at, graph_target_revision
                    FROM processing_job
                    WHERE file_id = pf.id
                    ORDER BY attempt DESC
                    LIMIT 1
                ) pj ON TRUE
                WHERE pf.status = 'COMPLETED'
                  AND pf.is_active = TRUE
                  AND pj.graph_sync_status IN ('PENDING', 'RUNNING')
                  AND (pj.graph_sync_updated_at IS NULL OR pj.graph_sync_updated_at < ?)
                ORDER BY pj.graph_sync_updated_at NULLS FIRST, pf.id
                """)
                .param(Timestamp.from(startedAt))
                .query((rs, rowNum) -> new ConfirmedCareerHook.ConfirmedCareerEvent(
                        rs.getString("file_id"),
                        rs.getString("employee_id"),
                        rs.getString("job_id"),
                        rs.getInt("graph_target_revision")
                ))
                .list();
    }

    private void enqueueRetry(ConfirmedCareerHook.ConfirmedCareerEvent event) {
        try {
            executor.execute(() -> {
                try {
                    confirmedCareerHook.onCareerConfirmed(event);
                } catch (RuntimeException e) {
                    log.warn("그래프 반영 재시도 훅 실행 실패 (fileId={}, employeeId={}, reason={})",
                            event.fileId(), event.employeeId(), e.getMessage());
                }
            });
        } catch (RejectedExecutionException e) {
            log.warn("그래프 반영 재시도 대기열 포화 (fileId={}, jobId={}): {}",
                    event.fileId(), event.latestJobId(), e.getMessage());
            markRetryQueueFull(event.latestJobId());
        }
    }

    private void markRetryQueueFull(String jobId) {
        if (jobId == null || jobId.isBlank()) {
            return;
        }
        try {
            transactionTemplate.executeWithoutResult(tx -> jdbcClient.sql("""
                    UPDATE processing_job
                    SET graph_sync_status = 'FAILED',
                        graph_sync_error = ?,
                        graph_sync_updated_at = NOW()
                    WHERE id = ?
                      AND graph_sync_status = 'PENDING'
                    """)
                    .params("그래프 반영 대기열이 가득 차 재시도를 시작할 수 없습니다. 잠시 후 다시 시도해 주세요.", jobId)
                    .update());
        } catch (RuntimeException dbEx) {
            log.error("그래프 반영 대기열 포화 상태 기록 실패 (jobId={})", jobId, dbEx);
        }
    }

    private static ExecutorService createBoundedExecutor() {
        AtomicInteger threadNumber = new AtomicInteger(1);
        ThreadFactory factory = runnable -> {
            Thread thread = new Thread(runnable, "profile-graph-sync-" + threadNumber.getAndIncrement());
            thread.setDaemon(true);
            return thread;
        };
        return new ThreadPoolExecutor(
                EXECUTOR_POOL_SIZE,
                EXECUTOR_POOL_SIZE,
                0L,
                TimeUnit.MILLISECONDS,
                new ArrayBlockingQueue<>(EXECUTOR_QUEUE_CAPACITY),
                factory,
                new ThreadPoolExecutor.AbortPolicy()
        );
    }

    @PreDestroy
    public void shutdown() {
        executor.shutdownNow();
    }

    private record LockedProfileFile(String fileId, String employeeId, ProfileFileStatus status, boolean isActive) {
    }

    private record LockedLatestJob(String jobId, GraphSyncStatus graphSyncStatus, int targetRevision) {
    }
}
