package com.jevra.server.notification;

import com.jevra.server.notification.SlackMessageClient.SlackUserRef;
import com.jevra.server.notification.SlackNotificationRepository.EndingParticipation;
import com.jevra.server.notification.SlackNotificationRepository.HrReviewSummary;
import com.jevra.server.notification.SlackNotificationRepository.TeamLeaderRecipient;
import com.jevra.server.notification.SlackNotificationRepository.UserRecipient;
import com.jevra.server.profile.ProfileReviewNotificationHandler;
import com.jevra.server.user.UserRepository;
import jakarta.annotation.PreDestroy;
import java.time.LocalDate;
import java.time.ZoneId;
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
import org.springframework.dao.DuplicateKeyException;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

/**
 * Slack Bot 알림 서비스 (#167, JEV-240).
 *
 * <ul>
 *   <li>{@code HR_REVIEW_REQUIRED}: AI 정규화가 {@code REVIEW_REQUIRED}로 커밋된 뒤 전용 스레드 풀에서 HR 채널 발송</li>
 *   <li>{@code PROJECT_END_TEAM_LEAD}: 종료 프로젝트 팀장 개인 DM ({@code organization_membership} 기준)</li>
 *   <li>{@code PROJECT_END_EMPLOYEE}: 종료 프로젝트 사원 경력 프로필 갱신 요청 DM ({@code SUBMITTED} 대기 건 있으면 SKIP)</li>
 * </ul>
 */
@Service
public class SlackNotificationService implements ProfileReviewNotificationHandler {

    static final String EVENT_HR_REVIEW = "HR_REVIEW_REQUIRED";
    static final String EVENT_PROJECT_END_TL = "PROJECT_END_TEAM_LEAD";
    static final String EVENT_PROJECT_END_EMP = "PROJECT_END_EMPLOYEE";
    private static final String TARGET_CHANNEL = "CHANNEL";
    private static final String TARGET_USER_DM = "USER_DM";
    private static final ZoneId KST = ZoneId.of("Asia/Seoul");
    /** 클라이언트 해시 라우터 경로. 버튼은 서버 중계 페이지 {@code /open{path}}가 {@code jevra://open{path}}로 앱을 연다. */
    static final String HR_REVIEW_PATH = "/hr/review";
    static final String TEAM_LEAD_REVIEW_PATH = "/manager/review";
    static final String CAREER_UPLOAD_PATH = "/career/upload";

    private static final Logger log = LoggerFactory.getLogger(SlackNotificationService.class);

    private final SlackNotificationProperties properties;
    private final SlackMessageClient slackMessageClient;
    private final SlackNotificationRepository repository;
    private final UserRepository userRepository;
    private final ExecutorService executor;

    public SlackNotificationService(
            SlackNotificationProperties properties,
            SlackMessageClient slackMessageClient,
            SlackNotificationRepository repository,
            UserRepository userRepository
    ) {
        this.properties = properties;
        this.slackMessageClient = slackMessageClient;
        this.repository = repository;
        this.userRepository = userRepository;
        this.executor = createBoundedExecutor(properties.poolSize(), properties.queueCapacity());
    }

    @Override
    public void onReviewRequiredAfterCommit(String fileId, String jobId, String employeeId, int version) {
        notifyHrReviewRequiredAsync(fileId, jobId, employeeId, version);
    }

    /** HR 검토 대기 채널 알림을 전용 비동기 풀에 등록한다. 실패해도 예외를 전파하지 않는다. */
    public void notifyHrReviewRequiredAsync(String fileId, String jobId, String employeeId, int version) {
        try {
            executor.execute(() -> notifyHrReviewRequired(fileId, jobId, employeeId, version));
        } catch (RejectedExecutionException e) {
            log.warn("Slack 알림 대기열 포화로 HR 검토 알림을 건너뜁니다 (fileId={}, jobId={}): {}",
                    fileId, jobId, e.getMessage());
        }
    }

    void notifyHrReviewRequired(String fileId, String jobId, String employeeId, int version) {
        String dedupKey = "HR_REVIEW:" + fileId + ":" + jobId;
        String channelId = properties.hrReviewChannelId();
        boolean claimed;
        try {
            claimed = repository.claim(
                    dedupKey,
                    EVENT_HR_REVIEW,
                    TARGET_CHANNEL,
                    channelId.isEmpty() ? null : channelId,
                    null,
                    employeeId
            );
        } catch (RuntimeException e) {
            log.warn("HR 검토 Slack 알림 이력 점유 실패 (dedupKey={}): {}", dedupKey, e.getMessage());
            return;
        }
        if (!claimed) {
            return;
        }

        if (channelId.isEmpty()) {
            safeMarkSkipped(dedupKey, "HR_REVIEW_CHANNEL_NOT_CONFIGURED");
            return;
        }

        try {
            HrReviewSummary summary = repository.findHrReviewSummary(fileId, employeeId);
            SlackMessage message = hrReviewMessage(summary, employeeId, fileId, version);
            String ts = slackMessageClient.postChannelMessage(channelId, message);
            repository.markSent(dedupKey, channelId, ts);
        } catch (RuntimeException e) {
            log.warn("HR 검토 Slack 알림 발송 실패 (dedupKey={}, channel={}): {}", dedupKey, channelId, e.getMessage());
            safeMarkFailed(dedupKey, e.getMessage());
        }
    }

    /** 매일 09:00 KST 프로젝트 종료(팀장·사원 DM) 배치. */
    @Scheduled(cron = "${jevra.slack.project-end-cron:0 0 9 * * *}", zone = "Asia/Seoul")
    public void runScheduledProjectEndNotifications() {
        LocalDate today = LocalDate.now(KST);
        BatchResult result = runProjectEndNotifications(today);
        if (result.total() > 0) {
            log.info("프로젝트 종료 Slack 알림 배치 완료 (date={}, sent={}, skipped={}, failed={}, deduplicated={})",
                    today, result.sent(), result.skipped(), result.failed(), result.deduplicated());
        }
    }

    /** 지정 기준일({@code today})의 종료 프로젝트 팀장·사원 DM을 발송한다. */
    public BatchResult runProjectEndNotifications(LocalDate today) {
        List<EndingParticipation> targets = repository.findEndingParticipations(today);
        int sent = 0;
        int skipped = 0;
        int failed = 0;
        int deduplicated = 0;

        for (EndingParticipation ep : targets) {
            List<TeamLeaderRecipient> leaders = repository.findTeamLeaders(ep.employeeId());
            if (leaders.isEmpty()) {
                String dedupKey = "PROJECT_END_TL:" + ep.participationId() + ":NONE:" + ep.periodKey();
                if (repository.claim(dedupKey, EVENT_PROJECT_END_TL, TARGET_USER_DM, null, null, ep.employeeId())) {
                    repository.markSkipped(dedupKey, "NO_ACTIVE_TEAM_LEADER");
                    skipped++;
                } else {
                    deduplicated++;
                }
            } else {
                for (TeamLeaderRecipient leader : leaders) {
                    String dedupKey = "PROJECT_END_TL:" + ep.participationId() + ":" + leader.userId() + ":" + ep.periodKey();
                    Outcome outcome = sendDirectNotification(
                            dedupKey,
                            EVENT_PROJECT_END_TL,
                            leader.userId(),
                            leader.email(),
                            leader.slackTeamId(),
                            leader.slackUserId(),
                            ep.employeeId(),
                            false,
                            teamLeadMessage(ep, leader.teamName())
                    );
                    switch (outcome) {
                        case SENT -> sent++;
                        case SKIPPED -> skipped++;
                        case FAILED -> failed++;
                        case DEDUPLICATED -> deduplicated++;
                    }
                }
            }

            Optional<UserRecipient> employeeUser = repository.findActiveUserByEmployeeId(ep.employeeId());
            if (employeeUser.isEmpty()) {
                String dedupKey = "PROJECT_END_EMP:" + ep.participationId() + ":NONE:" + ep.periodKey();
                if (repository.claim(dedupKey, EVENT_PROJECT_END_EMP, TARGET_USER_DM, null, null, ep.employeeId())) {
                    repository.markSkipped(dedupKey, "NO_ACTIVE_USER");
                    skipped++;
                } else {
                    deduplicated++;
                }
            } else {
                UserRecipient recipient = employeeUser.get();
                String dedupKey = "PROJECT_END_EMP:" + ep.participationId() + ":" + recipient.userId() + ":" + ep.periodKey();
                Outcome outcome = sendDirectNotification(
                        dedupKey,
                        EVENT_PROJECT_END_EMP,
                        recipient.userId(),
                        recipient.email(),
                        recipient.slackTeamId(),
                        recipient.slackUserId(),
                        ep.employeeId(),
                        true,
                        employeeMessage(ep)
                );
                switch (outcome) {
                    case SENT -> sent++;
                    case SKIPPED -> skipped++;
                    case FAILED -> failed++;
                    case DEDUPLICATED -> deduplicated++;
                }
            }
        }

        return new BatchResult(sent, skipped, failed, deduplicated);
    }

    private Outcome sendDirectNotification(
            String dedupKey,
            String eventType,
            long recipientUserId,
            String recipientEmail,
            String cachedSlackTeamId,
            String cachedSlackUserId,
            String employeeId,
            boolean skipIfPendingSubmission,
            SlackMessage message
    ) {
        if (!repository.claim(dedupKey, eventType, TARGET_USER_DM, blankToNull(cachedSlackUserId), recipientUserId, employeeId)) {
            return Outcome.DEDUPLICATED;
        }

        if (skipIfPendingSubmission && repository.hasPendingSubmission(employeeId)) {
            repository.markSkipped(dedupKey, "ALREADY_SUBMITTED");
            return Outcome.SKIPPED;
        }

        String slackUserId = blankToNull(cachedSlackUserId);
        // Slack 로그인으로 연동된 ID가 봇 워크스페이스가 아니면 DM이 실패하므로, 봇 워크스페이스 기준으로 다시 조회한다.
        boolean linkedToOtherWorkspace = slackUserId != null && !isBotWorkspace(cachedSlackTeamId);
        if (linkedToOtherWorkspace) {
            slackUserId = null;
        }
        if (slackUserId == null) {
            if (!properties.isLookupByEmailEnabled() || blankToNull(recipientEmail) == null) {
                repository.markSkipped(dedupKey, linkedToOtherWorkspace ? "SLACK_WORKSPACE_MISMATCH" : "SLACK_USER_NOT_LINKED");
                return Outcome.SKIPPED;
            }
            Optional<SlackUserRef> lookedUp;
            try {
                lookedUp = slackMessageClient.lookupUserByEmail(recipientEmail);
            } catch (RuntimeException e) {
                log.warn("Slack 이메일 조회 실패 (userId={}, email={}): {}", recipientUserId, recipientEmail, e.getMessage());
                repository.markSkipped(dedupKey, "SLACK_LOOKUP_FAILED: " + e.getMessage());
                return Outcome.SKIPPED;
            }
            if (lookedUp.isEmpty() || blankToNull(lookedUp.get().userId()) == null) {
                repository.markSkipped(dedupKey, "SLACK_USER_NOT_FOUND");
                return Outcome.SKIPPED;
            }
            SlackUserRef ref = lookedUp.get();
            slackUserId = ref.userId().trim();
            if (!linkedToOtherWorkspace) {
                cacheSlackIdentitySafely(recipientUserId, ref.teamId(), slackUserId);
            }
        }

        try {
            String ts = slackMessageClient.postDirectMessage(slackUserId, message);
            repository.markSent(dedupKey, slackUserId, ts);
            return Outcome.SENT;
        } catch (RuntimeException e) {
            log.warn("Slack DM 발송 실패 (dedupKey={}, slackUserId={}): {}", dedupKey, slackUserId, e.getMessage());
            safeMarkFailed(dedupKey, e.getMessage());
            return Outcome.FAILED;
        }
    }

    /**
     * 연동된 Slack 워크스페이스가 봇 워크스페이스와 같은지. 어느 한쪽을 알 수 없으면 기존 동작대로 연동 ID를 그대로 쓴다.
     */
    private boolean isBotWorkspace(String slackTeamId) {
        String teamId = blankToNull(slackTeamId);
        if (teamId == null) {
            return true;
        }
        try {
            return slackMessageClient.botTeamId().map(teamId::equals).orElse(true);
        } catch (RuntimeException e) {
            log.warn("Slack 봇 워크스페이스 확인 실패, 연동된 Slack ID로 발송을 시도합니다: {}", e.getMessage());
            return true;
        }
    }

    private void cacheSlackIdentitySafely(long userId, String slackTeamId, String slackUserId) {
        String teamId = blankToNull(slackTeamId);
        if (teamId == null) {
            return;
        }
        try {
            userRepository.linkSlackIdentity(userId, teamId, slackUserId);
        } catch (DuplicateKeyException e) {
            log.warn("Slack ID 캐시 저장 중 중복 충돌 (userId={}, slackUserId={})", userId, slackUserId);
        }
    }

    private void safeMarkSkipped(String dedupKey, String reason) {
        try {
            repository.markSkipped(dedupKey, reason);
        } catch (RuntimeException e) {
            log.warn("Slack 알림 SKIPPED 기록 실패 (dedupKey={}): {}", dedupKey, e.getMessage());
        }
    }

    private void safeMarkFailed(String dedupKey, String errorMessage) {
        try {
            repository.markFailed(dedupKey, errorMessage);
        } catch (RuntimeException e) {
            log.warn("Slack 알림 FAILED 기록 실패 (dedupKey={}): {}", dedupKey, e.getMessage());
        }
    }

    private SlackMessage hrReviewMessage(HrReviewSummary summary, String employeeId, String fileId, int version) {
        return new SlackMessage(
                "[JevRA] HR 검토 대기 알림",
                List.of(
                        "대상: %s (%s) / v%d".formatted(summary.employeeName(), employeeId, version),
                        "검토 항목: %d건 (묶음 %d개)".formatted(summary.reviewCount(), summary.clusterCount()),
                        "파일 ID: " + fileId
                ),
                "JevRA에서 검토하기",
                screenUrl(HR_REVIEW_PATH)
        );
    }

    private SlackMessage teamLeadMessage(EndingParticipation ep, String teamName) {
        return new SlackMessage(
                "[JevRA] 팀원 프로젝트 종료 안내",
                List.of(
                        "팀원: %s (%s) / %s".formatted(ep.employeeName(), ep.employeeId(), teamName),
                        "프로젝트: %s (%s)".formatted(ep.projectName(), ep.projectId()),
                        "종료 기준: " + ep.periodLabel()
                ),
                "JevRA에서 확인하기",
                screenUrl(TEAM_LEAD_REVIEW_PATH)
        );
    }

    private SlackMessage employeeMessage(EndingParticipation ep) {
        return new SlackMessage(
                "[JevRA] 프로젝트 종료 · 경력 프로필 갱신 요청",
                List.of(
                        "프로젝트: %s (%s)".formatted(ep.projectName(), ep.projectId()),
                        "종료 기준: " + ep.periodLabel(),
                        "프로젝트가 마무리되었습니다. 최신 수행이력을 경력 프로필에 반영해 제출해 주세요."
                ),
                "JevRA에서 경력 제출하기",
                screenUrl(CAREER_UPLOAD_PATH)
        );
    }

    private String screenUrl(String path) {
        return properties.frontendBaseUrl() + "/open" + path;
    }

    @PreDestroy
    void shutdown() {
        executor.shutdown();
        try {
            if (!executor.awaitTermination(3, TimeUnit.SECONDS)) {
                executor.shutdownNow();
            }
        } catch (InterruptedException e) {
            executor.shutdownNow();
            Thread.currentThread().interrupt();
        }
    }

    private static ExecutorService createBoundedExecutor(int poolSize, int queueCapacity) {
        AtomicInteger seq = new AtomicInteger(1);
        ThreadFactory threadFactory = r -> {
            Thread t = new Thread(r, "slack-notify-" + seq.getAndIncrement());
            t.setDaemon(true);
            return t;
        };
        return new ThreadPoolExecutor(
                poolSize,
                poolSize,
                0L,
                TimeUnit.MILLISECONDS,
                new ArrayBlockingQueue<>(queueCapacity),
                threadFactory,
                new ThreadPoolExecutor.AbortPolicy()
        );
    }

    private static String blankToNull(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    private enum Outcome {
        SENT, SKIPPED, FAILED, DEDUPLICATED
    }

    public record BatchResult(int sent, int skipped, int failed, int deduplicated) {
        public int total() {
            return sent + skipped + failed + deduplicated;
        }
    }
}
