package com.jevra.server.review;

import com.jevra.server.profile.GraphSyncStatus;
import com.jevra.server.profile.ProfileFileException;
import com.jevra.server.profile.ProfileFileStatus;
import com.jevra.server.review.dto.GraphSyncRetryResponse;
import com.jevra.server.review.dto.GraphSyncStatusResponse;
import jakarta.annotation.PreDestroy;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.Optional;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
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
    private final ConfirmedCareerHook confirmedCareerHook;
    private final ExecutorService executor;

    public ProfileGraphSyncService(
            JdbcClient jdbcClient,
            TransactionTemplate transactionTemplate,
            ConfirmedCareerHook confirmedCareerHook
    ) {
        this.jdbcClient = jdbcClient;
        this.transactionTemplate = transactionTemplate;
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

            GraphSyncStatus current = latestJob.graphSyncStatus();
            if (current == GraphSyncStatus.SYNCED
                    || current == GraphSyncStatus.RUNNING
                    || current == GraphSyncStatus.PENDING
                    || current == GraphSyncStatus.SUPERSEDED) {
                throw ProfileFileException.graphSyncConflict(
                        fileId,
                        current,
                        "이미 그래프 반영이 완료되었거나 진행·대기 중입니다. 현재 상태: " + current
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
