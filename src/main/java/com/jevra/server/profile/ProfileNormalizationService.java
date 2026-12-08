package com.jevra.server.profile;

import com.jevra.server.ai.AiNormalizeClient;
import com.jevra.server.ai.AiNormalizeException;
import com.jevra.server.ai.AiNormalizeProperties;
import com.jevra.server.ai.AiNormalizeResult;
import com.jevra.server.ai.dto.AiNormalizeRequest;
import com.jevra.server.ai.dto.AiNormalizeResponse;
import com.jevra.server.ai.dto.AiNormalizedMention;
import com.jevra.server.ai.dto.AiProcessingStage;
import com.jevra.server.profile.storage.ProfileFileNotFoundException;
import com.jevra.server.profile.storage.ProfileFileStorage;
import jakarta.annotation.PreDestroy;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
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
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 경력 파일 AI 정규화 비동기 실행·자동 재시도·상태 전이 및 마감 시각 기반 복구 서비스 (#32, JEV-109).
 *
 * <p>트랜잭션 커밋 후 크기가 제한된 전용 스레드 풀에서 실행하며,
 * 연결 실패·AI 5xx 오류에 한해 같은 {@code processing_job} 안에서 최대
 * {@code maxAutoRetries}(기본 1회) 자동 재시도를 수행하고 매 재시도마다
 * {@code processing_job.auto_retry_count}를 1 증가시킨다.
 * 응답 타임아웃({@code AI_TIMEOUT})은 AI 서버 중복 LLM 호출을 막기 위해 자동 재시도하지 않고
 * {@code FAILED}(수동 재처리 가능)로 마감한다.
 *
 * <p>롤링 배포 중 구 파드의 진행 중 작업을 덮어쓰지 않도록 기동 시 {@code RUNNING} 일괄 실패 처리는 하지 않고,
 * {@code processing_job.deadline_at}(업로드 후 15분)을 기준으로 주기적 만료 정리 및 미만료 {@code QUEUED} 작업 재등록을 수행한다.
 */
@Service
public class ProfileNormalizationService {

    static final String DEADLINE_EXCEEDED_CODE = "DEADLINE_EXCEEDED";
    static final String DEADLINE_EXCEEDED_MESSAGE = "정규화 작업 마감 시각(15분)을 초과하여 실패 처리되었습니다.";
    static final String SERVER_RESTARTED_CODE = "SERVER_RESTARTED";
    static final String SERVER_RESTARTED_MESSAGE = "서버 종료로 진행 중이던 정규화 작업이 중단되었습니다.";

    private static final Logger log = LoggerFactory.getLogger(ProfileNormalizationService.class);

    private final ProfileFileRepository repository;
    private final ProfileFileStorage storage;
    private final AiNormalizeClient aiNormalizeClient;
    private final AiNormalizeProperties properties;
    private final TransactionTemplate transactionTemplate;
    private final ObjectProvider<ProfileNormalizationResultHandler> resultHandlerProvider;
    private final ObjectProvider<ProfileAutoCompletionHandler> autoCompletionHandlerProvider;
    private final ObjectProvider<ProfileReviewNotificationHandler> reviewNotificationHandlerProvider;
    private final ExecutorService executor;

    public ProfileNormalizationService(
            ProfileFileRepository repository,
            ProfileFileStorage storage,
            AiNormalizeClient aiNormalizeClient,
            AiNormalizeProperties properties,
            TransactionTemplate transactionTemplate,
            ObjectProvider<ProfileNormalizationResultHandler> resultHandlerProvider
    ) {
        this(repository, storage, aiNormalizeClient, properties, transactionTemplate, resultHandlerProvider, null, null);
    }

    public ProfileNormalizationService(
            ProfileFileRepository repository,
            ProfileFileStorage storage,
            AiNormalizeClient aiNormalizeClient,
            AiNormalizeProperties properties,
            TransactionTemplate transactionTemplate,
            ObjectProvider<ProfileNormalizationResultHandler> resultHandlerProvider,
            ObjectProvider<ProfileAutoCompletionHandler> autoCompletionHandlerProvider
    ) {
        this(repository, storage, aiNormalizeClient, properties, transactionTemplate, resultHandlerProvider, autoCompletionHandlerProvider, null);
    }

    @Autowired
    public ProfileNormalizationService(
            ProfileFileRepository repository,
            ProfileFileStorage storage,
            AiNormalizeClient aiNormalizeClient,
            AiNormalizeProperties properties,
            TransactionTemplate transactionTemplate,
            ObjectProvider<ProfileNormalizationResultHandler> resultHandlerProvider,
            ObjectProvider<ProfileAutoCompletionHandler> autoCompletionHandlerProvider,
            ObjectProvider<ProfileReviewNotificationHandler> reviewNotificationHandlerProvider
    ) {
        this.repository = repository;
        this.storage = storage;
        this.aiNormalizeClient = aiNormalizeClient;
        this.properties = properties;
        this.transactionTemplate = transactionTemplate;
        this.resultHandlerProvider = resultHandlerProvider;
        this.autoCompletionHandlerProvider = autoCompletionHandlerProvider;
        this.reviewNotificationHandlerProvider = reviewNotificationHandlerProvider;
        this.executor = createBoundedExecutor(properties.poolSize(), properties.queueCapacity());
    }

    /**
     * 서버 기동 완료 시 마감 시각이 지난 작업을 {@code FAILED}로 정리하고,
     * 마감 전 {@code QUEUED} 작업을 다시 실행 대기열에 올린다.
     */
    @EventListener(ApplicationReadyEvent.class)
    public void onApplicationReady() {
        int expired = failExpiredJobs();
        if (expired > 0) {
            log.warn("서버 기동 시 마감 시각이 지난 정규화 작업 {}건을 FAILED(DEADLINE_EXCEEDED)로 정리했습니다.", expired);
        }
        int requeued = requeuePendingJobs();
        if (requeued > 0) {
            log.info("서버 기동 시 미만료 QUEUED 정규화 작업 {}건을 실행 대기열에 재등록했습니다.", requeued);
        }
    }

    /** 주기적으로 마감 시각({@code deadline_at})이 지난 {@code QUEUED}/{@code RUNNING} 작업을 실패 정리한다. */
    @Scheduled(
            initialDelayString = "${jevra.ai.normalize.sweep-initial-delay:60s}",
            fixedDelayString = "${jevra.ai.normalize.sweep-interval:60s}"
    )
    public void sweepExpiredJobs() {
        int expired = failExpiredJobs();
        if (expired > 0) {
            log.warn("마감 시각이 지난 정규화 작업 {}건을 FAILED(DEADLINE_EXCEEDED)로 정리했습니다.", expired);
        }
    }

    /** 마감 시각({@code deadline_at})이 지난 {@code QUEUED}/{@code RUNNING} 작업을 {@code FAILED}로 정리한다. */
    public int failExpiredJobs() {
        Integer expired = transactionTemplate.execute(
                status -> repository.failExpiredJobs(DEADLINE_EXCEEDED_CODE, DEADLINE_EXCEEDED_MESSAGE)
        );
        return expired == null ? 0 : expired;
    }

    /**
     * 마감 시각이 남아 있는 {@code QUEUED} 작업을 조회해 실행 대기열에 재등록한다.
     *
     * <p>실제 실행 시 {@link ProfileFileRepository#claimQueuedJob}이 원자적으로 1회만 점유하므로
     * 롤링 배포 중 구/신 파드가 동시에 재등록하더라도 중복 실행되지 않는다.
     */
    public int requeuePendingJobs() {
        List<ProfileFileRepository.QueuedJobRef> pending = repository.findUnexpiredQueuedJobs();
        int requeued = 0;
        for (ProfileFileRepository.QueuedJobRef job : pending) {
            try {
                executor.execute(() -> executeNormalization(job.fileId(), job.jobId()));
                requeued++;
            } catch (RejectedExecutionException e) {
                log.warn("기동 복구 대기열 포화로 재등록을 중단합니다 (fileId={}, jobId={}, 등록={}/{}): {}",
                        job.fileId(), job.jobId(), requeued, pending.size(), e.getMessage());
                break;
            }
        }
        return requeued;
    }

    /**
     * 현재 활성 트랜잭션이 있으면 커밋 직후에, 없으면 즉시 비동기 정규화 작업을 큐에 등록한다.
     *
     * <p>업로드 API(#31), 팀장 HR 전송 API(#81), 수동 재처리 API(#64)가 공통으로 호출한다.
     */
    public void enqueueAfterCommit(String fileId, String jobId) {
        if (TransactionSynchronizationManager.isActualTransactionActive()
                && TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    enqueue(fileId, jobId);
                }
            });
            return;
        }
        enqueue(fileId, jobId);
    }

    /** 커밋이 완료된 {@code (fileId, jobId)}의 비동기 정규화를 전용 스레드 풀에 제출한다. */
    public void enqueue(String fileId, String jobId) {
        try {
            executor.execute(() -> executeNormalization(fileId, jobId));
        } catch (RejectedExecutionException e) {
            log.warn("AI 정규화 작업 큐 포화 또는 종료 중 (fileId={}, jobId={}): {}", fileId, jobId, e.getMessage());
            markFailedSafely(
                    fileId,
                    jobId,
                    null,
                    "QUEUE_CAPACITY_EXCEEDED",
                    "현재 정규화 대기열이 가득 차 작업을 시작할 수 없습니다. 잠시 후 다시 시도해 주세요.",
                    true
            );
        }
    }

    /**
     * 단일 {@code (fileId, jobId)}의 정규화 전체 수명주기({@code QUEUED → RUNNING → SUCCEEDED/FAILED})를 실행한다.
     */
    void executeNormalization(String fileId, String jobId) {
        Optional<ProfileFileRepository.JobExecutionContext> claimed = claimQueuedJob(fileId, jobId);
        if (claimed.isEmpty()) {
            log.debug("이미 처리 중이거나 종료된 정규화 작업을 건너뜁니다 (fileId={}, jobId={})", fileId, jobId);
            return;
        }
        ProfileFileRepository.JobExecutionContext ctx = claimed.get();

        String markdown;
        try {
            byte[] content = storage.load(ctx.storagePath());
            markdown = new String(content, StandardCharsets.UTF_8);
        } catch (RuntimeException e) {
            boolean retryable = !(e instanceof ProfileFileNotFoundException);
            log.warn("경력 원본 파일 로드 실패 (fileId={}, jobId={}, storagePath={}, retryable={}): {}",
                    fileId, jobId, ctx.storagePath(), retryable, e.getMessage());
            markFailedSafely(
                    fileId,
                    jobId,
                    AiProcessingStage.SAVE,
                    "STORAGE_READ_FAILED",
                    "저장된 경력 원본 파일을 불러오지 못했습니다.",
                    retryable
            );
            return;
        }

        AiNormalizeRequest request = new AiNormalizeRequest(fileId, ctx.employeeId(), markdown);
        AiNormalizeResult result;
        try {
            result = invokeWithAutoRetry(fileId, jobId, request);
        } catch (AiNormalizeException e) {
            log.warn("AI 정규화 실패 (fileId={}, jobId={}, code={}, stage={}, retryable={}): {}",
                    fileId, jobId, e.getCode(), e.getStage(), e.isRetryable(), e.getUserMessage());
            markFailedSafely(fileId, jobId, e.getStage(), e.getCode(), e.getUserMessage(), e.isRetryable());
            return;
        } catch (RuntimeException e) {
            log.error("AI 정규화 중 예기치 않은 오류 (fileId={}, jobId={})", fileId, jobId, e);
            markFailedSafely(
                    fileId,
                    jobId,
                    AiProcessingStage.SAVE,
                    "INTERNAL_ERROR",
                    "정규화 처리 중 예기치 않은 오류가 발생했습니다.",
                    false
            );
            return;
        }

        try {
            completeSuccess(ctx, result);
        } catch (RuntimeException e) {
            log.error("AI 정규화 결과 반영 실패 (fileId={}, jobId={})", fileId, jobId, e);
            markFailedSafely(
                    fileId,
                    jobId,
                    AiProcessingStage.SAVE,
                    "RESULT_SAVE_FAILED",
                    "정규화 결과를 저장하는 중 오류가 발생했습니다.",
                    true
            );
        }
    }

    private AiNormalizeResult invokeWithAutoRetry(String fileId, String jobId, AiNormalizeRequest request) {
        int maxRetries = properties.maxAutoRetries();
        Duration backoff = properties.retryBackoff();
        int retriesDone = 0;

        while (true) {
            try {
                return aiNormalizeClient.normalize(request);
            } catch (AiNormalizeException e) {
                if (!e.isAutoRetryable() || retriesDone >= maxRetries) {
                    throw e;
                }
                retriesDone++;
                int updated = incrementAutoRetryInTx(jobId);
                if (updated == 0) {
                    // 작업이 외부에서 이미 중단·실패 처리된 경우 재시도하지 않는다.
                    log.warn("자동 재시도 건너뜀 — 작업이 이미 RUNNING 상태가 아닙니다 (fileId={}, jobId={}, code={})",
                            fileId, jobId, e.getCode());
                    throw e;
                }
                log.warn("AI 정규화 일시 오류로 자동 재시도 수행 ({}/{}, fileId={}, jobId={}, code={})",
                        retriesDone, maxRetries, fileId, jobId, e.getCode());
                if (!sleepBackoff(backoff)) {
                    throw new AiNormalizeException(
                            null,
                            SERVER_RESTARTED_CODE,
                            SERVER_RESTARTED_MESSAGE,
                            true,
                            false,
                            null
                    );
                }
            }
        }
    }

    private Optional<ProfileFileRepository.JobExecutionContext> claimQueuedJob(String fileId, String jobId) {
        return transactionTemplate.execute(status -> {
            Optional<ProfileFileRepository.JobExecutionContext> claimed = repository.claimQueuedJob(fileId, jobId);
            if (claimed.isEmpty()) {
                status.setRollbackOnly();
            }
            return claimed;
        });
    }

    private int incrementAutoRetryInTx(String jobId) {
        Integer updated = transactionTemplate.execute(status -> repository.incrementAutoRetryCount(jobId));
        return updated == null ? 0 : updated;
    }

    private void completeSuccess(ProfileFileRepository.JobExecutionContext ctx, AiNormalizeResult result) {
        AiNormalizeResponse response = result.response();
        ProfileFileStatus nextStatus = response.resolveFileStatus();
        String catalogVersion = blankToNull(response.standardVersion());
        String modelVersion = extractModelVersion(response);

        Runnable postCommitHook = transactionTemplate.execute(status -> {
            boolean transitioned = repository.markJobSucceeded(
                    ctx.fileId(),
                    ctx.jobId(),
                    ctx.employeeId(),
                    ctx.version(),
                    nextStatus,
                    catalogVersion,
                    modelVersion,
                    result.payloadSha256()
            );
            if (!transitioned) {
                log.warn("정규화 성공 결과 반영 건너뜀 — 작업 또는 파일 상태가 이미 변경되었습니다 (fileId={}, jobId={}, targetStatus={})",
                        ctx.fileId(), ctx.jobId(), nextStatus);
                status.setRollbackOnly();
                return null;
            }
            ProfileNormalizationResultHandler handler = resultHandlerProvider.getIfAvailable();
            if (handler != null) {
                handler.onNormalized(ctx.fileId(), ctx.jobId(), ctx.employeeId(), response);
            }
            if (nextStatus == ProfileFileStatus.COMPLETED && autoCompletionHandlerProvider != null) {
                ProfileAutoCompletionHandler autoHandler = autoCompletionHandlerProvider.getIfAvailable();
                if (autoHandler != null) {
                    return autoHandler.onAutoCompletedInTx(ctx.fileId()).orElse(null);
                }
            }
            if (nextStatus == ProfileFileStatus.REVIEW_REQUIRED && reviewNotificationHandlerProvider != null) {
                ProfileReviewNotificationHandler notifyHandler = reviewNotificationHandlerProvider.getIfAvailable();
                if (notifyHandler != null) {
                    return () -> notifyHandler.onReviewRequiredAfterCommit(
                            ctx.fileId(), ctx.jobId(), ctx.employeeId(), ctx.version()
                    );
                }
            }
            return null;
        });

        if (postCommitHook != null) {
            try {
                postCommitHook.run();
            } catch (RuntimeException e) {
                log.warn("정규화 커밋 후 후속 훅 실행 실패 — PostgreSQL 상태는 유지됨 (fileId={}, employeeId={}, status={}, reason={})",
                        ctx.fileId(), ctx.employeeId(), nextStatus, e.getMessage());
            }
        }
    }

    private void markFailedSafely(
            String fileId,
            String jobId,
            AiProcessingStage stage,
            String code,
            String message,
            boolean retryable
    ) {
        String dbStage = sanitizeStageForDb(stage);
        try {
            boolean updated = Boolean.TRUE.equals(transactionTemplate.execute(status ->
                    repository.markJobFailed(fileId, jobId, dbStage, code, message, retryable)
            ));
            if (!updated) {
                log.warn("정규화 실패 상태 반영 건너뜀 — 작업이 이미 종료되었거나 상태가 변경되었습니다 (fileId={}, jobId={}, code={})",
                        fileId, jobId, code);
            }
        } catch (RuntimeException dbEx) {
            log.error("정규화 실패 상태 기록 중 DB 오류 (fileId={}, jobId={}, code={})", fileId, jobId, code, dbEx);
        }
    }

    /**
     * {@code processing_job.failure_stage} CHECK 제약
     * ({@code PARSE|PREPROCESS|JUDGE|RETRY|OUTPUT|SAVE})에 맞는 값만 DB에 기록한다.
     */
    static String sanitizeStageForDb(AiProcessingStage stage) {
        if (stage == null) {
            return null;
        }
        return switch (stage) {
            case PARSE, PREPROCESS, JUDGE, RETRY, OUTPUT, SAVE -> stage.name();
            case NORMALIZE -> null;
        };
    }

    private static String extractModelVersion(AiNormalizeResponse response) {
        if (response.normalized() == null || response.normalized().mentions() == null) {
            return null;
        }
        List<AiNormalizedMention> mentions = response.normalized().mentions();
        for (AiNormalizedMention mention : mentions) {
            if (mention != null && mention.modelVersion() != null && !mention.modelVersion().isBlank()) {
                return mention.modelVersion().trim();
            }
        }
        return null;
    }

    private static String blankToNull(String value) {
        return (value == null || value.isBlank()) ? null : value.trim();
    }

    private static boolean sleepBackoff(Duration backoff) {
        if (backoff == null || backoff.isZero() || backoff.isNegative()) {
            return true;
        }
        try {
            Thread.sleep(backoff.toMillis());
            return true;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        }
    }

    private static ExecutorService createBoundedExecutor(int poolSize, int queueCapacity) {
        AtomicInteger threadNumber = new AtomicInteger(1);
        ThreadFactory factory = runnable -> {
            Thread thread = new Thread(runnable, "profile-normalize-" + threadNumber.getAndIncrement());
            thread.setDaemon(true);
            return thread;
        };
        return new ThreadPoolExecutor(
                poolSize,
                poolSize,
                0L,
                TimeUnit.MILLISECONDS,
                new ArrayBlockingQueue<>(queueCapacity),
                factory,
                new ThreadPoolExecutor.AbortPolicy()
        );
    }

    @PreDestroy
    public void shutdown() {
        executor.shutdownNow();
    }
}
