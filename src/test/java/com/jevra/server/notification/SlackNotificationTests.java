package com.jevra.server.notification;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.jevra.server.TestcontainersConfiguration;
import com.jevra.server.ai.AiNormalizeException;
import com.jevra.server.ai.AiNormalizeProperties;
import com.jevra.server.ai.MockAiNormalizeClient;
import com.jevra.server.ai.dto.AiProcessingStage;
import com.jevra.server.notification.SlackMessageClient.SlackApiException;
import com.jevra.server.notification.SlackMessageClient.SlackUserRef;
import com.jevra.server.notification.SlackNotificationService.BatchResult;
import com.jevra.server.profile.ProfileFileRepository;
import com.jevra.server.profile.ProfileFileService;
import com.jevra.server.profile.ProfileNormalizationResultHandler;
import com.jevra.server.profile.ProfileNormalizationService;
import com.jevra.server.profile.ProfileReviewNotificationHandler;
import com.jevra.server.profile.dto.ProfileFileUploadResponse;
import com.jevra.server.profile.storage.ProfileFileStorage;
import com.jevra.server.user.Role;
import com.jevra.server.user.User;
import com.jevra.server.user.UserRepository;
import java.nio.charset.StandardCharsets;
import java.sql.Date;
import java.time.Duration;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.support.TransactionTemplate;

/** Slack Bot 알림 3종 통합 테스트 (#167, JEV-240). */
@SpringBootTest
@Import(TestcontainersConfiguration.class)
@TestPropertySource(properties = {
        "jevra.slack.mode=mock",
        "jevra.slack.hr-review-channel-id=C0HRREVIEW",
        "jevra.slack.frontend-base-url=https://p3-4.skala-ai.com/",
        "jevra.slack.lookup-by-email-enabled=true"
})
class SlackNotificationTests {

    private static final String HR_CHANNEL = "C0HRREVIEW";
    private static final AtomicInteger SEQ = new AtomicInteger(90000);

    @Autowired
    SlackNotificationService notificationService;

    @Autowired
    ProfileFileService profileFileService;

    @Autowired
    ProfileFileRepository profileFileRepository;

    @Autowired
    ProfileFileStorage storage;

    @Autowired
    AiNormalizeProperties aiNormalizeProperties;

    @Autowired
    TransactionTemplate transactionTemplate;

    @Autowired
    ObjectProvider<ProfileNormalizationResultHandler> resultHandlerProvider;

    @Autowired
    UserRepository userRepository;

    @Autowired
    JdbcClient jdbcClient;

    @MockitoBean
    SlackMessageClient slackMessageClient;

    @BeforeEach
    void setUp() {
        reset(slackMessageClient);
    }

    @Test
    void REVIEW_REQUIRED_전환시_HR_채널_알림을_1회_발송하고_COMPLETED는_보내지_않는다() throws Exception {
        when(slackMessageClient.postChannelMessage(eq(HR_CHANNEL), any(SlackMessage.class)))
                .thenReturn("1700000000.000100");

        String empId = createEmployee("홍길동");
        User hr = createUser(Role.HR, empId, "T01", "UHR01" + nextSeq());

        byte[] reviewMd = ("# 구성원 " + empId + "\n- 역할: InfraSA\n").getBytes(StandardCharsets.UTF_8);
        ProfileFileUploadResponse reviewUpload = profileFileService.registerMarkdownFile(
                empId, "review.md", reviewMd, hr.id()
        );

        awaitFileStatus(reviewUpload.fileId(), "REVIEW_REQUIRED");
        String dedupKey = "HR_REVIEW:" + reviewUpload.fileId() + ":" + reviewUpload.latestJobId();
        awaitNotificationStatus(dedupKey, "SENT");

        ArgumentCaptor<SlackMessage> messageCaptor = ArgumentCaptor.forClass(SlackMessage.class);
        verify(slackMessageClient, times(1)).postChannelMessage(eq(HR_CHANNEL), messageCaptor.capture());
        SlackMessage sent = messageCaptor.getValue();
        assertThat(sent.fallbackText())
                .contains("홍길동")
                .contains(empId)
                .contains(reviewUpload.fileId())
                .contains("https://p3-4.skala-ai.com/open/hr/review");
        // 해시 라우터 주소로 HR 검토 화면을 여는 버튼
        assertThat(sent.buttonLabel()).isEqualTo("JevRA에서 검토하기");
        assertThat(sent.buttonUrl()).isEqualTo("https://p3-4.skala-ai.com/open/hr/review");

        // 동일 dedup_key 재호출 시 중복 발송 없음
        notificationService.notifyHrReviewRequired(
                reviewUpload.fileId(), reviewUpload.latestJobId(), empId, reviewUpload.version()
        );
        verify(slackMessageClient, times(1)).postChannelMessage(eq(HR_CHANNEL), any(SlackMessage.class));

        // COMPLETED 전환 시 추가 알림 없음
        reset(slackMessageClient);
        byte[] completedMd = ("# 구성원 " + empId + "\n" + MockAiNormalizeClient.COMPLETED_MARKER + "\n")
                .getBytes(StandardCharsets.UTF_8);
        ProfileFileUploadResponse completedUpload = profileFileService.registerMarkdownFile(
                empId, "completed.md", completedMd, hr.id()
        );
        awaitFileStatus(completedUpload.fileId(), "COMPLETED");
        Thread.sleep(150);

        verifyNoInteractions(slackMessageClient);
        Integer completedLogs = jdbcClient.sql("SELECT COUNT(*) FROM slack_notification_log WHERE dedup_key = ?")
                .param("HR_REVIEW:" + completedUpload.fileId() + ":" + completedUpload.latestJobId())
                .query(Integer.class)
                .single();
        assertThat(completedLogs).isZero();
    }

    @Test
    void FAILED_전환시_HR_검토_알림_훅을_호출하지_않는다() throws Exception {
        String empId = createEmployee("실패테스터");
        User hr = createUser(Role.HR, empId, null, null);
        String fileId = insertQueuedFileAndJob(empId, hr.id());
        String jobId = "job-" + fileId;

        AtomicInteger hookCalls = new AtomicInteger();
        StaticListableBeanFactory factory = new StaticListableBeanFactory();
        factory.addBean("hook", (ProfileReviewNotificationHandler) (f, j, e, v) -> hookCalls.incrementAndGet());
        ObjectProvider<ProfileReviewNotificationHandler> hookProvider =
                factory.getBeanProvider(ProfileReviewNotificationHandler.class);

        ProfileNormalizationService failingService = new ProfileNormalizationService(
                profileFileRepository,
                storage,
                req -> {
                    throw new AiNormalizeException(AiProcessingStage.JUDGE, "MOCK_FAIL", "실패", false, false, null);
                },
                aiNormalizeProperties,
                transactionTemplate,
                resultHandlerProvider,
                null,
                hookProvider
        );

        failingService.enqueueAfterCommit(fileId, jobId);
        awaitFileStatus(fileId, "FAILED");
        assertThat(hookCalls.get()).isZero();
    }

    @Test
    void HR_알림_발송_예외가_나도_정규화_DB_상태는_유지되고_FAILED로_기록된다() throws Exception {
        when(slackMessageClient.postChannelMessage(eq(HR_CHANNEL), any(SlackMessage.class)))
                .thenThrow(new SlackApiException("Slack chat.postMessage 실패: channel_not_found"));

        String empId = createEmployee("예외테스터");
        User hr = createUser(Role.HR, empId, null, null);

        byte[] reviewMd = ("# 구성원 " + empId + "\n- 역할: InfraSA\n").getBytes(StandardCharsets.UTF_8);
        ProfileFileUploadResponse upload = profileFileService.registerMarkdownFile(
                empId, "review-fail.md", reviewMd, hr.id()
        );

        awaitFileStatus(upload.fileId(), "REVIEW_REQUIRED");
        String dedupKey = "HR_REVIEW:" + upload.fileId() + ":" + upload.latestJobId();
        awaitNotificationStatus(dedupKey, "FAILED");

        String fileStatus = jdbcClient.sql("SELECT status FROM profile_file WHERE id = ?")
                .param(upload.fileId())
                .query(String.class)
                .single();
        assertThat(fileStatus).isEqualTo("REVIEW_REQUIRED");

        Map<String, Object> logRow = jdbcClient.sql(
                        "SELECT status, error_message FROM slack_notification_log WHERE dedup_key = ?")
                .param(dedupKey)
                .query()
                .singleRow();
        assertThat(logRow.get("status")).isEqualTo("FAILED");
        assertThat((String) logRow.get("error_message")).contains("channel_not_found");
    }

    @Test
    void 프로젝트_종료_배치_Dday와_월단위_익월1일_발송_및_재실행_중복방지() {
        when(slackMessageClient.postDirectMessage(anyString(), any(SlackMessage.class))).thenReturn("1700000000.000200");

        LocalDate firstOfJune = LocalDate.of(2099, 6, 1);

        String leaderEmpId = createEmployee("김팀장");
        String realTeamId = createTeam("클라우드팀", leaderEmpId);
        User leaderUser = createUser(Role.TEAM_LEAD, leaderEmpId, "T01", "ULEAD" + nextSeq());

        // 캐시(employee.current_team_id)는 다른 팀으로 일부러 어긋나게 설정 (#11 검증)
        String wrongLeaderEmpId = createEmployee("오류캐시팀장");
        String cachedTeamId = createTeam("구팀", wrongLeaderEmpId);
        createUser(Role.TEAM_LEAD, wrongLeaderEmpId, "T01", "UWRONG" + nextSeq());

        String empId = createEmployee("이사원", cachedTeamId);
        User empUser = createUser(Role.EMPLOYEE, empId, "T01", "UEMP" + nextSeq());
        insertOrgMembership(empId, realTeamId, true, true);

        String ddayProjectId = createProject("차세대 플랫폼 구축");
        String monthOnlyProjectId = createProject("레거시 고도화");

        String pDday = insertParticipation(empId, ddayProjectId, hrUserId(), firstOfJune, null, "DIRECT", true);
        String pMonth = insertParticipation(empId, monthOnlyProjectId, hrUserId(), null, "2099-05", "COLLABORATION", true);

        // 제외 대상: 비활성, MENTION, INFERRED, 종료일 미지정(진행중)
        insertParticipation(empId, ddayProjectId, hrUserId(), firstOfJune, null, "DIRECT", false);
        insertParticipation(empId, ddayProjectId, hrUserId(), firstOfJune, null, "MENTION", true);
        insertParticipation(empId, ddayProjectId, hrUserId(), firstOfJune, null, "INFERRED", true);
        insertParticipation(empId, ddayProjectId, hrUserId(), null, null, "DIRECT", true);

        // 1일이 아닌 날(2099-06-02)은 2099-05 월단위 대상을 발송하지 않는다
        BatchResult nonFirst = notificationService.runProjectEndNotifications(LocalDate.of(2099, 6, 2));
        assertThat(nonFirst.total()).isZero();
        verifyNoInteractions(slackMessageClient);

        // 2099-06-01 실행: D-day 1건(팀장+사원) + 2099-05 월단위 1건(팀장+사원) = 4건 발송
        BatchResult firstRun = notificationService.runProjectEndNotifications(firstOfJune);
        assertThat(firstRun.sent()).isEqualTo(4);
        assertThat(firstRun.skipped()).isZero();
        assertThat(firstRun.failed()).isZero();

        ArgumentCaptor<SlackMessage> leaderMessages = ArgumentCaptor.forClass(SlackMessage.class);
        verify(slackMessageClient, times(2)).postDirectMessage(eq(leaderUser.slackUserId()), leaderMessages.capture());
        assertThat(leaderMessages.getAllValues())
                .allSatisfy(m -> assertThat(m.buttonUrl()).isEqualTo("https://p3-4.skala-ai.com/open/manager/review"));
        assertThat(leaderMessages.getAllValues().stream().map(SlackMessage::fallbackText).toList())
                .anySatisfy(t -> assertThat(t).contains("차세대 플랫폼 구축").contains("2099-06-01").contains("클라우드팀"))
                .anySatisfy(t -> assertThat(t).contains("레거시 고도화").contains("2099-05월 종료 예정(정확한 일자 확인 필요)"));

        ArgumentCaptor<SlackMessage> empMessages = ArgumentCaptor.forClass(SlackMessage.class);
        verify(slackMessageClient, times(2)).postDirectMessage(eq(empUser.slackUserId()), empMessages.capture());
        assertThat(empMessages.getAllValues())
                .allSatisfy(m -> {
                    assertThat(m.buttonLabel()).isEqualTo("JevRA에서 경력 제출하기");
                    assertThat(m.buttonUrl()).isEqualTo("https://p3-4.skala-ai.com/open/career/upload");
                });
        assertThat(empMessages.getAllValues().stream().map(SlackMessage::fallbackText).toList())
                .anySatisfy(t -> assertThat(t).contains("차세대 플랫폼 구축").contains("2099-06-01"))
                .anySatisfy(t -> assertThat(t).contains("레거시 고도화").contains("2099-05월 종료 예정(정확한 일자 확인 필요)"));

        // 같은 날짜 재실행 시 중복 발송 0건
        BatchResult secondRun = notificationService.runProjectEndNotifications(firstOfJune);
        assertThat(secondRun.sent()).isZero();
        assertThat(secondRun.deduplicated()).isEqualTo(4);
        verify(slackMessageClient, times(4)).postDirectMessage(anyString(), any(SlackMessage.class));

        List<String> keys = jdbcClient.sql(
                        "SELECT dedup_key FROM slack_notification_log WHERE employee_id = ? ORDER BY dedup_key")
                .param(empId)
                .query(String.class)
                .list();
        assertThat(keys).containsExactlyInAnyOrder(
                "PROJECT_END_TL:" + pDday + ":" + leaderUser.id() + ":2099-06-01",
                "PROJECT_END_EMP:" + pDday + ":" + empUser.id() + ":2099-06-01",
                "PROJECT_END_TL:" + pMonth + ":" + leaderUser.id() + ":2099-05",
                "PROJECT_END_EMP:" + pMonth + ":" + empUser.id() + ":2099-05"
        );
    }

    @Test
    void SUBMITTED_제출_대기중이면_사원_DM은_SKIP되고_팀장_DM만_발송된다() {
        when(slackMessageClient.postDirectMessage(anyString(), any(SlackMessage.class))).thenReturn("1700000000.000300");

        LocalDate today = LocalDate.of(2099, 7, 15);
        String leaderEmpId = createEmployee("박팀장");
        String teamId = createTeam("데이터팀", leaderEmpId);
        User leaderUser = createUser(Role.TEAM_LEAD, leaderEmpId, "T01", "ULEAD" + nextSeq());

        String empId = createEmployee("최사원");
        User empUser = createUser(Role.EMPLOYEE, empId, "T01", "UEMP" + nextSeq());
        insertOrgMembership(empId, teamId, true, true);

        jdbcClient.sql("""
                        INSERT INTO profile_submission (id, employee_id, submitted_by_user_id, markdown_content, sha256, status)
                        VALUES (?, ?, ?, '# md', ?, 'SUBMITTED')
                        """)
                .params("sub-" + nextSeq(), empId, empUser.id(), "a".repeat(64))
                .update();

        String projectId = createProject("데이터 파이프라인");
        String pId = insertParticipation(empId, projectId, hrUserId(), today, null, "DIRECT", true);

        BatchResult result = notificationService.runProjectEndNotifications(today);
        assertThat(result.sent()).isEqualTo(1);
        assertThat(result.skipped()).isEqualTo(1);

        verify(slackMessageClient, times(1)).postDirectMessage(eq(leaderUser.slackUserId()), any(SlackMessage.class));

        Map<String, Object> empLog = jdbcClient.sql(
                        "SELECT status, error_message FROM slack_notification_log WHERE dedup_key = ?")
                .param("PROJECT_END_EMP:" + pId + ":" + empUser.id() + ":" + today)
                .query()
                .singleRow();
        assertThat(empLog.get("status")).isEqualTo("SKIPPED");
        assertThat(empLog.get("error_message")).isEqualTo("ALREADY_SUBMITTED");
    }

    @Test
    void 미연동_사용자는_lookupByEmail로_조회해_캐시후_DM발송하고_미존재면_SKIP한다() {
        LocalDate today = LocalDate.of(2099, 8, 20);

        String leaderEmpId = createEmployee("정팀장");
        String teamId = createTeam("보안팀", leaderEmpId);
        User leaderUser = createUser(Role.TEAM_LEAD, leaderEmpId, null, null);

        String empId = createEmployee("강사원");
        User empUser = createUser(Role.EMPLOYEE, empId, null, null);
        insertOrgMembership(empId, teamId, true, true);

        String resolvedLeaderSlackId = "ULOOKUP" + nextSeq();
        when(slackMessageClient.lookupUserByEmail(leaderUser.email()))
                .thenReturn(java.util.Optional.of(new SlackUserRef("T09WORKSPACE", resolvedLeaderSlackId)));
        when(slackMessageClient.lookupUserByEmail(empUser.email()))
                .thenReturn(java.util.Optional.empty());
        when(slackMessageClient.postDirectMessage(eq(resolvedLeaderSlackId), any(SlackMessage.class)))
                .thenReturn("1700000000.000400");

        String projectId = createProject("제로트러스트 구축");
        String pId = insertParticipation(empId, projectId, hrUserId(), today, null, "DIRECT", true);

        BatchResult result = notificationService.runProjectEndNotifications(today);
        assertThat(result.sent()).isEqualTo(1);
        assertThat(result.skipped()).isEqualTo(1);

        verify(slackMessageClient, times(1)).postDirectMessage(eq(resolvedLeaderSlackId), any(SlackMessage.class));

        // 팀장 users 행에 (slack_team_id, slack_user_id) 캐시 저장 확인
        User cachedLeader = userRepository.findById(leaderUser.id()).orElseThrow();
        assertThat(cachedLeader.slackTeamId()).isEqualTo("T09WORKSPACE");
        assertThat(cachedLeader.slackUserId()).isEqualTo(resolvedLeaderSlackId);

        Map<String, Object> empLog = jdbcClient.sql(
                        "SELECT status, error_message FROM slack_notification_log WHERE dedup_key = ?")
                .param("PROJECT_END_EMP:" + pId + ":" + empUser.id() + ":" + today)
                .query()
                .singleRow();
        assertThat(empLog.get("status")).isEqualTo("SKIPPED");
        assertThat(empLog.get("error_message")).isEqualTo("SLACK_USER_NOT_FOUND");
    }

    @Test
    void 봇과_다른_워크스페이스로_연동된_사용자는_봇_워크스페이스에서_이메일로_재조회해_DM한다() {
        LocalDate today = LocalDate.of(2099, 9, 10);
        when(slackMessageClient.botTeamId()).thenReturn(java.util.Optional.of("T01BOT"));

        String leaderEmpId = createEmployee("윤팀장");
        String teamId = createTeam("플랫폼팀", leaderEmpId);
        String otherLeaderSlackId = "UOTHERL" + nextSeq();
        User leaderUser = createUser(Role.TEAM_LEAD, leaderEmpId, "T99OTHER", otherLeaderSlackId);

        String empId = createEmployee("한사원");
        String otherEmpSlackId = "UOTHERE" + nextSeq();
        User empUser = createUser(Role.EMPLOYEE, empId, "T99OTHER", otherEmpSlackId);
        insertOrgMembership(empId, teamId, true, true);

        String botLeaderSlackId = "UBOTL" + nextSeq();
        when(slackMessageClient.lookupUserByEmail(leaderUser.email()))
                .thenReturn(java.util.Optional.of(new SlackUserRef("T01BOT", botLeaderSlackId)));
        when(slackMessageClient.lookupUserByEmail(empUser.email()))
                .thenReturn(java.util.Optional.empty());
        when(slackMessageClient.postDirectMessage(eq(botLeaderSlackId), any(SlackMessage.class)))
                .thenReturn("1700000000.000500");

        String projectId = createProject("멀티 워크스페이스");
        String pId = insertParticipation(empId, projectId, hrUserId(), today, null, "DIRECT", true);

        BatchResult result = notificationService.runProjectEndNotifications(today);
        assertThat(result.sent()).isEqualTo(1);
        assertThat(result.skipped()).isEqualTo(1);

        verify(slackMessageClient, times(1)).postDirectMessage(eq(botLeaderSlackId), any(SlackMessage.class));
        verify(slackMessageClient, never()).postDirectMessage(eq(otherLeaderSlackId), any(SlackMessage.class));
        verify(slackMessageClient, never()).postDirectMessage(eq(otherEmpSlackId), any(SlackMessage.class));

        // 로그인용 Slack 연동(다른 워크스페이스)은 덮어쓰지 않는다.
        User leaderAfter = userRepository.findById(leaderUser.id()).orElseThrow();
        assertThat(leaderAfter.slackTeamId()).isEqualTo("T99OTHER");
        assertThat(leaderAfter.slackUserId()).isEqualTo(otherLeaderSlackId);

        Map<String, Object> empLog = jdbcClient.sql(
                        "SELECT status, error_message FROM slack_notification_log WHERE dedup_key = ?")
                .param("PROJECT_END_EMP:" + pId + ":" + empUser.id() + ":" + today)
                .query()
                .singleRow();
        assertThat(empLog.get("status")).isEqualTo("SKIPPED");
        assertThat(empLog.get("error_message")).isEqualTo("SLACK_USER_NOT_FOUND");
    }

    // --- helpers ---

    private static int nextSeq() {
        return SEQ.incrementAndGet();
    }

    private String createEmployee(String displayName) {
        return createEmployee(displayName, null);
    }

    private String createEmployee(String displayName, String currentTeamId) {
        String id = "SN" + nextSeq();
        jdbcClient.sql("INSERT INTO employee (id, display_name, current_team_id) VALUES (?, ?, ?)")
                .params(id, displayName, currentTeamId)
                .update();
        return id;
    }

    private String createTeam(String name, String leaderEmployeeId) {
        String id = "T" + nextSeq();
        jdbcClient.sql("INSERT INTO team (id, name, leader_employee_id) VALUES (?, ?, ?)")
                .params(id, name, leaderEmployeeId)
                .update();
        return id;
    }

    private void insertOrgMembership(String employeeId, String teamId, boolean isCurrent, boolean isActive) {
        jdbcClient.sql("""
                        INSERT INTO organization_membership (id, employee_id, team_id, start_date, is_current, is_active)
                        VALUES (?, ?, ?, DATE '2025-01-01', ?, ?)
                        """)
                .params("om-" + nextSeq(), employeeId, teamId, isCurrent, isActive)
                .update();
    }

    private String createProject(String name) {
        String id = "P" + nextSeq();
        jdbcClient.sql("""
                        INSERT INTO project (id, name, business_type, project_year, contract_start_month)
                        VALUES (?, ?, '구축', 2099, '2099-01')
                        """)
                .params(id, name)
                .update();
        return id;
    }

    private User createUser(Role role, String employeeId, String slackTeamId, String slackUserId) {
        String suffix = UUID.randomUUID().toString().substring(0, 8);
        User user = userRepository.insert(
                "slack-test-" + suffix + "@sk.com",
                null,
                "User-" + suffix,
                role,
                employeeId
        );
        if (slackTeamId != null && slackUserId != null) {
            userRepository.linkSlackIdentity(user.id(), slackTeamId, slackUserId);
            return userRepository.findById(user.id()).orElseThrow();
        }
        return user;
    }

    private long hrUserId() {
        String suffix = UUID.randomUUID().toString().substring(0, 8);
        return userRepository.insert("hr-fixture-" + suffix + "@sk.com", null, "HR", Role.HR).id();
    }

    private String insertParticipation(
            String employeeId,
            String projectId,
            long uploaderUserId,
            LocalDate endDate,
            String endMonth,
            String relationType,
            boolean isActive
    ) {
        int n = nextSeq();
        String fileId = "pf-" + n;
        String rowId = "sr-" + n;
        String decId = "dl-" + n;
        String partId = "part-" + n;
        String sha = String.format("%064d", n);

        jdbcClient.sql("""
                        INSERT INTO profile_file (id, employee_id, input_kind, file_name, sha256, version, status, is_active, uploaded_by)
                        VALUES (?, ?, 'MARKDOWN', 'f.md', ?, ?, 'COMPLETED', FALSE, ?)
                        """)
                .params(fileId, employeeId, sha, n, uploaderUserId)
                .update();
        jdbcClient.sql("""
                        INSERT INTO source_row (id, file_id, employee_id, line, section)
                        VALUES (?, ?, ?, 1, '프로젝트')
                        """)
                .params(rowId, fileId, employeeId)
                .update();
        jdbcClient.sql("""
                        INSERT INTO decision_log (id, source_row_id, mention_id, source_field, raw_text, entity_type, standard_id, status, method, is_latest)
                        VALUES (?, ?, ?, 'project', 'proj', 'PROJECT', ?, 'AUTO_CONFIRMED', 'RULE', TRUE)
                        """)
                .params(decId, rowId, "m-" + n, projectId)
                .update();
        jdbcClient.sql("""
                        INSERT INTO participation (id, employee_id, project_id, end_date, end_month, relation_type, source_row_id, decision_id, source_file_id, is_active)
                        VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                        """)
                .params(
                        partId,
                        employeeId,
                        projectId,
                        endDate == null ? null : Date.valueOf(endDate),
                        endMonth,
                        relationType,
                        rowId,
                        decId,
                        fileId,
                        isActive
                )
                .update();
        return partId;
    }

    private String insertQueuedFileAndJob(String employeeId, long uploaderUserId) {
        int n = nextSeq();
        String fileId = "pf-fail-" + n;
        String jobId = "job-" + fileId;
        String storagePath = storage.save(employeeId, fileId, "# fail\n".getBytes(StandardCharsets.UTF_8));
        jdbcClient.sql("""
                        INSERT INTO profile_file (id, employee_id, input_kind, file_name, storage_path, sha256, version, status, is_active, uploaded_by)
                        VALUES (?, ?, 'MARKDOWN', 'fail.md', ?, ?, 1, 'QUEUED', FALSE, ?)
                        """)
                .params(fileId, employeeId, storagePath, String.format("%064d", n), uploaderUserId)
                .update();
        jdbcClient.sql("""
                        INSERT INTO processing_job (id, file_id, attempt, status, deadline_at)
                        VALUES (?, ?, 1, 'QUEUED', NOW() + INTERVAL '15 minutes')
                        """)
                .params(jobId, fileId)
                .update();
        return fileId;
    }

    private void awaitFileStatus(String fileId, String expected) throws InterruptedException {
        long deadline = System.nanoTime() + Duration.ofSeconds(10).toNanos();
        String last = null;
        while (System.nanoTime() < deadline) {
            last = jdbcClient.sql("SELECT status FROM profile_file WHERE id = ?")
                    .param(fileId)
                    .query(String.class)
                    .single();
            if (expected.equals(last)) {
                return;
            }
            Thread.sleep(50);
        }
        throw new AssertionError("profile_file(" + fileId + ") expected=" + expected + ", last=" + last);
    }

    private void awaitNotificationStatus(String dedupKey, String expected) throws InterruptedException {
        long deadline = System.nanoTime() + Duration.ofSeconds(10).toNanos();
        String last = null;
        while (System.nanoTime() < deadline) {
            last = jdbcClient.sql("SELECT status FROM slack_notification_log WHERE dedup_key = ?")
                    .param(dedupKey)
                    .query(String.class)
                    .optional()
                    .orElse(null);
            if (expected.equals(last)) {
                return;
            }
            Thread.sleep(50);
        }
        throw new AssertionError("slack_notification_log(" + dedupKey + ") expected=" + expected + ", last=" + last);
    }
}
