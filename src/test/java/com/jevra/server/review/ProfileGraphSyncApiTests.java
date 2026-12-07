package com.jevra.server.review;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jevra.server.TestcontainersConfiguration;
import com.jevra.server.auth.AccessTokenIssuer;
import com.jevra.server.user.Role;
import com.jevra.server.user.User;
import com.jevra.server.user.UserRepository;
import java.math.BigDecimal;
import java.sql.Date;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.MockMvc;

/**
 * #107 (JEV-167) API-025·026 경력 파일 Neo4j 그래프 반영 상태 조회·실패 재시도 및 재투영 통합 테스트.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
class ProfileGraphSyncApiTests {

    private static final AtomicInteger TEST_ID_SEQ = new AtomicInteger(780_000);

    @Autowired
    MockMvc mockMvc;

    @Autowired
    AccessTokenIssuer accessTokenIssuer;

    @Autowired
    UserRepository userRepository;

    @Autowired
    JdbcTemplate jdbcTemplate;

    @Autowired
    ProfileGraphSyncService profileGraphSyncService;

    @MockitoSpyBean
    ConfirmedCareerHook confirmedCareerHook;

    @Test
    void 미인증은_401이고_비_HR_역할은_403으로_차단된다() throws Exception {
        mockMvc.perform(get("/api/v1/profile-files/file-any/graph-sync"))
                .andExpect(status().isUnauthorized());
        mockMvc.perform(post("/api/v1/profile-files/file-any/graph-sync-retries"))
                .andExpect(status().isUnauthorized());
        mockMvc.perform(post("/api/v1/profile-files/file-any/reproject"))
                .andExpect(status().isUnauthorized());

        for (Role role : List.of(Role.EMPLOYEE, Role.TEAM_LEAD, Role.PM)) {
            User user = createUser(role, "권한테스트-" + role.name());
            String token = bearer(user);
            mockMvc.perform(get("/api/v1/profile-files/file-any/graph-sync")
                            .header(HttpHeaders.AUTHORIZATION, token))
                    .andExpect(status().isForbidden());
            mockMvc.perform(post("/api/v1/profile-files/file-any/graph-sync-retries")
                            .header(HttpHeaders.AUTHORIZATION, token))
                    .andExpect(status().isForbidden());
            mockMvc.perform(post("/api/v1/profile-files/file-any/reproject")
                            .header(HttpHeaders.AUTHORIZATION, token))
                    .andExpect(status().isForbidden());
        }
    }

    @Test
    void 최신_작업_기준으로_그래프_반영_상태와_실패_사유를_조회한다() throws Exception {
        String tag = uniqueTag();
        User hr = createUser(Role.HR, "김인사-" + tag);
        String hrToken = bearer(hr);

        String empId = "EMP_GS_" + tag;
        seedEmployee(empId, "그래프대상-" + tag);

        // 1) FAILED 상태 파일 (이전 attempt는 SUPERSEDED, 최신 attempt는 FAILED)
        String failedFileId = seedProfileFile(empId, 1, "COMPLETED", true, hr.id());
        Instant t1 = Instant.parse("2026-12-01T01:00:00Z");
        Instant t2 = Instant.parse("2026-12-01T02:30:00Z");
        seedJob(failedFileId, 1, "SUCCEEDED", "SUPERSEDED", 1, 0, "old error", t1);
        seedJob(failedFileId, 2, "SUCCEEDED", "FAILED", 2, 0, "Neo4j connection refused", t2);

        mockMvc.perform(get("/api/v1/profile-files/{fileId}/graph-sync", failedFileId)
                        .header(HttpHeaders.AUTHORIZATION, hrToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.fileId").value(failedFileId))
                .andExpect(jsonPath("$.status").value("FAILED"))
                .andExpect(jsonPath("$.updatedAt").value(t2.toString()))
                .andExpect(jsonPath("$.errorMessage").value("Neo4j connection refused"));

        // 2) SYNCED 상태 파일 — errorMessage는 null이어야 한다
        String syncedFileId = seedProfileFile(empId, 2, "COMPLETED", false, hr.id());
        Instant t3 = Instant.parse("2026-12-01T03:00:00Z");
        seedJob(syncedFileId, 1, "SUCCEEDED", "SYNCED", 1, 1, null, t3);

        mockMvc.perform(get("/api/v1/profile-files/{fileId}/graph-sync", syncedFileId)
                        .header(HttpHeaders.AUTHORIZATION, hrToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.fileId").value(syncedFileId))
                .andExpect(jsonPath("$.status").value("SYNCED"))
                .andExpect(jsonPath("$.updatedAt").value(t3.toString()))
                .andExpect(jsonPath("$.errorMessage").isEmpty());

        // 3) 작업 이력이 없는 파일 — NOT_REQUESTED + uploaded_at fallback
        String noJobFileId = seedProfileFile(empId, 3, "QUEUED", false, hr.id());
        mockMvc.perform(get("/api/v1/profile-files/{fileId}/graph-sync", noJobFileId)
                        .header(HttpHeaders.AUTHORIZATION, hrToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.fileId").value(noJobFileId))
                .andExpect(jsonPath("$.status").value("NOT_REQUESTED"))
                .andExpect(jsonPath("$.updatedAt").isNotEmpty());

        // 4) 존재하지 않는 파일 — 404
        mockMvc.perform(get("/api/v1/profile-files/{fileId}/graph-sync", "file-missing-" + tag)
                        .header(HttpHeaders.AUTHORIZATION, hrToken))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("PROFILE_FILE_NOT_FOUND"));
    }

    @Test
    void 실패한_확정_활성_파일의_그래프_반영을_단독_재시도하면_202와_함께_비동기_훅이_실행된다() throws Exception {
        String tag = uniqueTag();
        User hr = createUser(Role.HR, "김인사-" + tag);
        String hrToken = bearer(hr);

        String empId = "EMP_GSR_" + tag;
        seedEmployee(empId, "재시도대상-" + tag);
        String fileId = seedProfileFile(empId, 1, "COMPLETED", true, hr.id());
        String jobId = seedJob(
                fileId, 1, "SUCCEEDED", "FAILED", 3, 2,
                "Neo4j timeout", Instant.parse("2026-12-01T04:00:00Z")
        );

        CountDownLatch latch = new CountDownLatch(1);
        AtomicReference<ConfirmedCareerHook.ConfirmedCareerEvent> captured = new AtomicReference<>();
        doAnswer(invocation -> {
            ConfirmedCareerHook.ConfirmedCareerEvent event = invocation.getArgument(0);
            if (fileId.equals(event.fileId())) {
                captured.set(event);
                latch.countDown();
            }
            return null;
        }).when(confirmedCareerHook).onCareerConfirmed(any(ConfirmedCareerHook.ConfirmedCareerEvent.class));

        mockMvc.perform(post("/api/v1/profile-files/{fileId}/graph-sync-retries", fileId)
                        .header(HttpHeaders.AUTHORIZATION, hrToken))
                .andExpect(status().isAccepted())
                .andExpect(jsonPath("$.fileId").value(fileId))
                .andExpect(jsonPath("$.status").value("PENDING"));

        assertThat(latch.await(5, TimeUnit.SECONDS)).isTrue();
        ConfirmedCareerHook.ConfirmedCareerEvent event = captured.get();
        assertThat(event).isNotNull();
        assertThat(event.fileId()).isEqualTo(fileId);
        assertThat(event.employeeId()).isEqualTo(empId);
        assertThat(event.latestJobId()).isEqualTo(jobId);
        assertThat(event.graphTargetRevision()).isEqualTo(4);

        // DB 상태 확인: PENDING, revision +1, error cleared
        var row = jdbcTemplate.queryForMap(
                "SELECT graph_sync_status, graph_target_revision, graph_sync_error FROM processing_job WHERE id = ?",
                jobId
        );
        assertThat(row.get("graph_sync_status")).isEqualTo("PENDING");
        assertThat(((Number) row.get("graph_target_revision")).intValue()).isEqualTo(4);
        assertThat(row.get("graph_sync_error")).isNull();

        // 이미 PENDING 상태가 되었으므로 중복 재시도 요청은 409 GRAPH_SYNC_CONFLICT
        mockMvc.perform(post("/api/v1/profile-files/{fileId}/graph-sync-retries", fileId)
                        .header(HttpHeaders.AUTHORIZATION, hrToken))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("GRAPH_SYNC_CONFLICT"))
                .andExpect(jsonPath("$.graphSyncStatus").value("PENDING"));
    }

    @Test
    void 재시도_불가_상태에서는_409_GRAPH_SYNC_CONFLICT_또는_404를_반환한다() throws Exception {
        String tag = uniqueTag();
        User hr = createUser(Role.HR, "김인사-" + tag);
        String hrToken = bearer(hr);

        String empId = "EMP_GSC_" + tag;
        seedEmployee(empId, "충돌대상-" + tag);

        // 1) 미확정(REVIEW_REQUIRED) 파일
        String reviewFileId = seedProfileFile(empId, 1, "REVIEW_REQUIRED", false, hr.id());
        seedJob(reviewFileId, 1, "SUCCEEDED", "FAILED", 1, 0, "err", Instant.now());
        mockMvc.perform(post("/api/v1/profile-files/{fileId}/graph-sync-retries", reviewFileId)
                        .header(HttpHeaders.AUTHORIZATION, hrToken))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("GRAPH_SYNC_CONFLICT"));

        // 2) 비활성 확정 파일
        String inactiveFileId = seedProfileFile(empId, 2, "COMPLETED", false, hr.id());
        seedJob(inactiveFileId, 1, "SUCCEEDED", "FAILED", 1, 0, "err", Instant.now());
        mockMvc.perform(post("/api/v1/profile-files/{fileId}/graph-sync-retries", inactiveFileId)
                        .header(HttpHeaders.AUTHORIZATION, hrToken))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("GRAPH_SYNC_CONFLICT"));

        // 3) FAILED가 아닌 활성 확정 파일 — 실패 재시도 API라 요청 전(NOT_REQUESTED)·대기·진행·완료·대체는 모두 409
        int version = 3;
        for (String blockedStatus : List.of("NOT_REQUESTED", "PENDING", "RUNNING", "SYNCED", "SUPERSEDED")) {
            String empEach = "EMP_GSC_" + blockedStatus + "_" + tag;
            seedEmployee(empEach, "차단-" + blockedStatus);
            String fileId = seedProfileFile(empEach, version++, "COMPLETED", true, hr.id());
            seedJob(fileId, 1, "SUCCEEDED", blockedStatus, 1, 1, null, Instant.now());

            mockMvc.perform(post("/api/v1/profile-files/{fileId}/graph-sync-retries", fileId)
                            .header(HttpHeaders.AUTHORIZATION, hrToken))
                    .andExpect(status().isConflict())
                    .andExpect(jsonPath("$.code").value("GRAPH_SYNC_CONFLICT"))
                    .andExpect(jsonPath("$.graphSyncStatus").value(blockedStatus));
        }

        // 4) 존재하지 않는 파일 — 404
        mockMvc.perform(post("/api/v1/profile-files/{fileId}/graph-sync-retries", "file-none-" + tag)
                        .header(HttpHeaders.AUTHORIZATION, hrToken))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("PROFILE_FILE_NOT_FOUND"));
    }

    @Test
    void 서버가_다시_뜨면_기동_전에_멈춘_PENDING_RUNNING_그래프_반영만_다시_실행한다() throws Exception {
        String tag = uniqueTag();
        User hr = createUser(Role.HR, "김인사-" + tag);
        Instant beforeStart = Instant.now().minus(1, ChronoUnit.HOURS);

        // 다시 실행할 것: 활성 확정 파일의 최신 작업이 서버가 뜨기 전부터 PENDING·RUNNING에 머문 경우
        String pendingEmp = "EMP_GSP_" + tag;
        seedEmployee(pendingEmp, "대기복구-" + tag);
        String pendingFile = seedProfileFile(pendingEmp, 1, "COMPLETED", true, hr.id());
        String pendingJob = seedJob(pendingFile, 1, "SUCCEEDED", "PENDING", 3, 2, null, beforeStart);

        // 상태 갱신 시각이 없는 작업(V11 이전)도 기동 전에 멈춘 것으로 본다.
        String runningEmp = "EMP_GSU_" + tag;
        seedEmployee(runningEmp, "진행복구-" + tag);
        String runningFile = seedProfileFile(runningEmp, 1, "COMPLETED", true, hr.id());
        String runningJob = seedJob(runningFile, 1, "SUCCEEDED", "RUNNING", 2, 1, null, null);

        // 다시 실행하지 않을 것 1: 이전 회차만 PENDING이고 최신 작업은 FAILED
        String olderEmp = "EMP_GSO_" + tag;
        seedEmployee(olderEmp, "이전회차-" + tag);
        String olderFile = seedProfileFile(olderEmp, 1, "COMPLETED", true, hr.id());
        seedJob(olderFile, 1, "SUCCEEDED", "PENDING", 1, 0, null, beforeStart);
        seedJob(olderFile, 2, "SUCCEEDED", "FAILED", 2, 0, "Neo4j timeout", beforeStart);

        // 다시 실행하지 않을 것 2: 활성이 아닌 파일
        String inactiveEmp = "EMP_GSI_" + tag;
        seedEmployee(inactiveEmp, "비활성-" + tag);
        String inactiveFile = seedProfileFile(inactiveEmp, 1, "COMPLETED", false, hr.id());
        seedJob(inactiveFile, 1, "SUCCEEDED", "PENDING", 1, 0, null, beforeStart);

        // 다시 실행하지 않을 것 3: 서버가 뜬 뒤에 대기열에 오른 작업 (이 서버가 처리한다)
        String freshEmp = "EMP_GSF_" + tag;
        seedEmployee(freshEmp, "기동후-" + tag);
        String freshFile = seedProfileFile(freshEmp, 1, "COMPLETED", true, hr.id());
        seedJob(freshFile, 1, "SUCCEEDED", "PENDING", 1, 0, null, Instant.now());

        Set<String> seeded = Set.of(pendingFile, runningFile, olderFile, inactiveFile, freshFile);
        assertThat(profileGraphSyncService.findInterruptedSyncs().stream()
                .filter(event -> seeded.contains(event.fileId()))
                .toList())
                .containsExactlyInAnyOrder(
                        new ConfirmedCareerHook.ConfirmedCareerEvent(pendingFile, pendingEmp, pendingJob, 3),
                        new ConfirmedCareerHook.ConfirmedCareerEvent(runningFile, runningEmp, runningJob, 2)
                );

        CountDownLatch latch = new CountDownLatch(2);
        List<String> recovered = new CopyOnWriteArrayList<>();
        doAnswer(invocation -> {
            ConfirmedCareerHook.ConfirmedCareerEvent event = invocation.getArgument(0);
            if (seeded.contains(event.fileId())) {
                recovered.add(event.fileId());
                latch.countDown();
            }
            return null;
        }).when(confirmedCareerHook).onCareerConfirmed(any(ConfirmedCareerHook.ConfirmedCareerEvent.class));

        profileGraphSyncService.onApplicationReady();

        assertThat(latch.await(5, TimeUnit.SECONDS)).isTrue();
        assertThat(recovered).containsExactlyInAnyOrder(pendingFile, runningFile);
    }

    @Test
    void 재투영_API는_한글_헤더와_압축_날짜와_미래_종료_팀을_복구한다() throws Exception {
        String tag = uniqueTag();
        User hr = createUser(Role.HR, "김인사-" + tag);
        String hrToken = bearer(hr);

        String empId = "EMP_RP_" + tag;
        seedEmployee(empId, "재투영대상-" + tag);
        String fileId = seedProfileFile(empId, 1, "COMPLETED", true, hr.id());
        String jobId = seedJob(fileId, 1, "SUCCEEDED", "SYNCED", 1, 1, null, Instant.now());

        String jobCode = nextId("J");
        jdbcTemplate.update("INSERT INTO job (id, name) VALUES (?, ?)", jobCode, "개발-" + tag);
        String ssProfile = nextId("SS");
        String ssMember = nextId("SS");
        jdbcTemplate.update("INSERT INTO skillset (id, job_id, name) VALUES (?, ?, ?)", ssProfile, jobCode, "백엔드-" + tag);
        jdbcTemplate.update("INSERT INTO skillset (id, job_id, name) VALUES (?, ?, ?)", ssMember, jobCode, "아키텍처-" + tag);

        String projCompact = nextId("P");
        String projYm = nextId("P");
        String projNoise = nextId("P");
        for (String pid : List.of(projCompact, projYm, projNoise)) {
            jdbcTemplate.update("""
                    INSERT INTO project (id, name, business_type, project_year, contract_start_month, is_internal)
                    VALUES (?, ?, '구축', 2026, '2026-01', FALSE)
                    """, pid, "프로젝트-" + pid);
        }

        String teamPast = nextId("T");
        String teamCurrentFutureEnd = nextId("T");
        String teamFutureStart = nextId("T");
        for (String tid : List.of(teamPast, teamCurrentFutureEnd, teamFutureStart)) {
            jdbcTemplate.update("INSERT INTO team (id, name) VALUES (?, ?)", tid, "팀-" + tid);
        }

        // 기존 왜곡 데이터(level=1, career_months=null)가 재투영 후 비활성화되는지 검증
        String staleRowId = seedSourceRow(fileId, empId, 1, "프로필", "경력 및 직무 전문성 요약",
                """
                {"전체 경력": "28.4년", "근속연수": "14.2년"}
                """);
        String profileSsRow = seedSourceRow(fileId, empId, 2, "프로필", "경력 및 직무 전문성 요약",
                """
                {"직무": "개발", "직무등급": "G3", "스킬셋": "백엔드", "스킬셋 수준": "Lv.3", "직무별 경력": "17년 0개월", "스킬셋 부여일": "2026-06-03"}
                """);
        String memberSsRow = seedSourceRow(fileId, empId, 3, "보유역량 및 기술", "직무 및 스킬셋",
                """
                {"직무": "개발", "직무등급": "G3", "스킬셋": "아키텍처", "스킬셋레벨": "Lv.5", "경력": "1년 6개월", "설명": "전사 설계", "레벨 사유": "리드 수행"}
                """);
        String p1Row = seedSourceRow(fileId, empId, 4, "프로젝트 수행이력", "최근 5년",
                """
                {"프로젝트": "P1", "시작일": "20260107", "종료일": "20260630"}
                """);
        String p2Row = seedSourceRow(fileId, empId, 5, "프로젝트 수행이력", "5~10년 전",
                """
                {"프로젝트": "P2", "시작일": "202103", "종료일": "현재"}
                """);
        String p3Row = seedSourceRow(fileId, empId, 6, "프로젝트 수행이력", "10년 이전",
                """
                {"프로젝트": "P3", "시작일": "0년 4개월", "종료일": ""}
                """);

        LocalDate today = LocalDate.now(ZoneId.of("Asia/Seoul"));
        String t1Row = seedSourceRow(fileId, empId, 7, "경력 및 이력", "주요 경력",
                """
                {"팀 이름": "과거팀", "시작일": "2020-01-01", "종료일": "2022-12-31"}
                """);
        String t2Row = seedSourceRow(fileId, empId, 8, "경력 및 이력", "주요 경력",
                """
                {"팀 이름": "현소속팀", "시작일": "%s", "종료일": "%s"}
                """.formatted(today.minusMonths(6), today.plusMonths(6)));
        String t3Row = seedSourceRow(fileId, empId, 9, "경력 및 이력", "주요 경력",
                """
                {"팀 이름": "예정팀", "시작일": "%s", "종료일": "%s"}
                """.formatted(today.plusMonths(1), today.plusMonths(12)));

        seedSourceRow(fileId, empId, 10, "프로필", "핵심역량", """
                {"내용": "대규모 분산 시스템 설계"}
                """);
        seedSourceRow(fileId, empId, 11, "자격 및 전문활동", "전문가활동", """
                {"구분": "사외", "활동명": "컨퍼런스 발표", "기간": "202503"}
                """);
        seedSourceRow(fileId, empId, 12, "자격 및 전문활동", "포상", """
                {"수상명": "우수 아키텍트상", "수상일": "20250515"}
                """);

        seedConfirmedDecision(jobId, profileSsRow, "직무등급", "G3", "JOB_GRADE", "G3");
        String decProfileSs = seedConfirmedDecision(jobId, profileSsRow, "스킬셋", "백엔드", "SKILLSET", ssProfile);
        seedConfirmedDecision(jobId, memberSsRow, "직무등급", "G3", "JOB_GRADE", "G3");
        seedConfirmedDecision(jobId, memberSsRow, "스킬셋", "아키텍처", "SKILLSET", ssMember);
        seedConfirmedDecision(jobId, p1Row, "프로젝트", "P1", "PROJECT", projCompact);
        seedConfirmedDecision(jobId, p2Row, "프로젝트", "P2", "PROJECT", projYm);
        seedConfirmedDecision(jobId, p3Row, "프로젝트", "P3", "PROJECT", projNoise);
        seedConfirmedDecision(jobId, t1Row, "팀 이름", "과거팀", "TEAM", teamPast);
        seedConfirmedDecision(jobId, t2Row, "팀 이름", "현소속팀", "TEAM", teamCurrentFutureEnd);
        seedConfirmedDecision(jobId, t3Row, "팀 이름", "예정팀", "TEAM", teamFutureStart);

        String staleEjsId = "ejs-stale-" + tag;
        jdbcTemplate.update("""
                INSERT INTO employee_job_skillset (
                    id, employee_id, job_grade_id, skillset_id, source_kind,
                    level, career_months, granted_date, evidence, source_row_id, decision_id, source_file_id, is_active
                )
                VALUES (?, ?, 'G3', ?, 'MERGED', 1, NULL, NULL, '{}'::jsonb, ?, ?, ?, TRUE)
                """, staleEjsId, empId, ssProfile, staleRowId, decProfileSs, fileId);

        Integer decisionCountBefore = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM decision_log WHERE job_id = ?", Integer.class, jobId
        );

        AtomicReference<ConfirmedCareerHook.ConfirmedCareerEvent> captured = new AtomicReference<>();
        doAnswer(invocation -> {
            ConfirmedCareerHook.ConfirmedCareerEvent event = invocation.getArgument(0);
            if (fileId.equals(event.fileId())) {
                captured.set(event);
            }
            return null;
        }).when(confirmedCareerHook).onCareerConfirmed(any(ConfirmedCareerHook.ConfirmedCareerEvent.class));

        mockMvc.perform(post("/api/v1/profile-files/{fileId}/reproject", fileId)
                        .header(HttpHeaders.AUTHORIZATION, hrToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.fileId").value(fileId))
                .andExpect(jsonPath("$.status").value("PENDING"));

        // 동기 훅 호출 및 revision 증가, decision_log 불변 확인
        ConfirmedCareerHook.ConfirmedCareerEvent event = captured.get();
        assertThat(event).isEqualTo(new ConfirmedCareerHook.ConfirmedCareerEvent(fileId, empId, jobId, 2));
        assertThat(jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM decision_log WHERE job_id = ?", Integer.class, jobId
        )).isEqualTo(decisionCountBefore);

        // 1) profile_career
        Map<String, Object> career = jdbcTemplate.queryForMap(
                "SELECT total_years, tenure_years FROM profile_career WHERE employee_id = ?", empId
        );
        assertThat((BigDecimal) career.get("total_years")).isEqualByComparingTo("28.4");
        assertThat((BigDecimal) career.get("tenure_years")).isEqualByComparingTo("14.2");

        // 2) employee_job_skillset (기존 행 비활성화 + 신규 2건 level/career_months/granted_date/source_kind 복구)
        assertThat(jdbcTemplate.queryForObject(
                "SELECT is_active FROM employee_job_skillset WHERE id = ?", Boolean.class, staleEjsId
        )).isFalse();

        Map<String, Object> profileSs = jdbcTemplate.queryForMap("""
                SELECT source_kind, level, career_months, granted_date
                FROM employee_job_skillset
                WHERE employee_id = ? AND skillset_id = ? AND is_active = TRUE
                """, empId, ssProfile);
        assertThat(profileSs.get("source_kind")).isEqualTo("PROFILE_JOB");
        assertThat(((Number) profileSs.get("level")).intValue()).isEqualTo(3);
        assertThat(((Number) profileSs.get("career_months")).intValue()).isEqualTo(204);
        assertThat(((Date) profileSs.get("granted_date")).toLocalDate()).isEqualTo(LocalDate.of(2026, 6, 3));

        Map<String, Object> memberSs = jdbcTemplate.queryForMap("""
                SELECT source_kind, level, career_months, description, level_reason
                FROM employee_job_skillset
                WHERE employee_id = ? AND skillset_id = ? AND is_active = TRUE
                """, empId, ssMember);
        assertThat(memberSs.get("source_kind")).isEqualTo("MEMBER_JOB");
        assertThat(((Number) memberSs.get("level")).intValue()).isEqualTo(5);
        assertThat(((Number) memberSs.get("career_months")).intValue()).isEqualTo(18);
        assertThat(memberSs.get("description")).isEqualTo("전사 설계");
        assertThat(memberSs.get("level_reason")).isEqualTo("리드 수행");

        // 3) participation (YYYYMMDD / YYYYMM+현재 / 노이즈 기간 문자열)
        Map<String, Object> p1 = jdbcTemplate.queryForMap("""
                SELECT start_date, end_date, start_month, end_month, is_ongoing
                FROM participation WHERE employee_id = ? AND project_id = ? AND is_active = TRUE
                """, empId, projCompact);
        assertThat(((Date) p1.get("start_date")).toLocalDate()).isEqualTo(LocalDate.of(2026, 1, 7));
        assertThat(((Date) p1.get("end_date")).toLocalDate()).isEqualTo(LocalDate.of(2026, 6, 30));
        assertThat(p1.get("start_month")).isEqualTo("2026-01");
        assertThat(p1.get("end_month")).isEqualTo("2026-06");
        assertThat(p1.get("is_ongoing")).isEqualTo(false);

        Map<String, Object> p2 = jdbcTemplate.queryForMap("""
                SELECT start_date, end_date, start_month, is_ongoing
                FROM participation WHERE employee_id = ? AND project_id = ? AND is_active = TRUE
                """, empId, projYm);
        assertThat(p2.get("start_date")).isNull();
        assertThat(p2.get("end_date")).isNull();
        assertThat(p2.get("start_month")).isEqualTo("2021-03");
        assertThat(p2.get("is_ongoing")).isEqualTo(true);

        Map<String, Object> p3 = jdbcTemplate.queryForMap("""
                SELECT start_date, end_date, start_month
                FROM participation WHERE employee_id = ? AND project_id = ? AND is_active = TRUE
                """, empId, projNoise);
        assertThat(p3.get("start_date")).isNull();
        assertThat(p3.get("end_date")).isNull();
        assertThat(p3.get("start_month")).isNull();

        // 4) organization_membership (미래 종료일 현소속 팀만 is_current=true)
        assertThat(jdbcTemplate.queryForObject(
                "SELECT is_current FROM organization_membership WHERE employee_id = ? AND team_id = ? AND is_active = TRUE",
                Boolean.class, empId, teamPast
        )).isFalse();
        assertThat(jdbcTemplate.queryForObject(
                "SELECT is_current FROM organization_membership WHERE employee_id = ? AND team_id = ? AND is_active = TRUE",
                Boolean.class, empId, teamCurrentFutureEnd
        )).isTrue();
        assertThat(jdbcTemplate.queryForObject(
                "SELECT is_current FROM organization_membership WHERE employee_id = ? AND team_id = ? AND is_active = TRUE",
                Boolean.class, empId, teamFutureStart
        )).isFalse();

        // 5) core_competency / expert_activity / award (한글 subsection 매칭)
        assertThat(jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM core_competency WHERE employee_id = ? AND is_active = TRUE",
                Integer.class, empId
        )).isEqualTo(1);
        assertThat(jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM expert_activity WHERE employee_id = ? AND is_active = TRUE",
                Integer.class, empId
        )).isEqualTo(1);
        assertThat(jdbcTemplate.queryForObject(
                "SELECT award_date FROM award WHERE employee_id = ? AND is_active = TRUE",
                Date.class, empId
        ).toLocalDate()).isEqualTo(LocalDate.of(2025, 5, 15));
    }

    @Test
    void 재투영_불가_상태는_409_또는_404이고_그래프_훅이_실패해도_RDB_재투영은_유지된다() throws Exception {
        String tag = uniqueTag();
        User hr = createUser(Role.HR, "김인사-" + tag);
        String hrToken = bearer(hr);

        String empId = "EMP_RPC_" + tag;
        seedEmployee(empId, "재투영예외-" + tag);

        String reviewFileId = seedProfileFile(empId, 1, "REVIEW_REQUIRED", false, hr.id());
        mockMvc.perform(post("/api/v1/profile-files/{fileId}/reproject", reviewFileId)
                        .header(HttpHeaders.AUTHORIZATION, hrToken))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("GRAPH_SYNC_CONFLICT"));

        String inactiveFileId = seedProfileFile(empId, 2, "COMPLETED", false, hr.id());
        mockMvc.perform(post("/api/v1/profile-files/{fileId}/reproject", inactiveFileId)
                        .header(HttpHeaders.AUTHORIZATION, hrToken))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("GRAPH_SYNC_CONFLICT"));

        mockMvc.perform(post("/api/v1/profile-files/{fileId}/reproject", "file-missing-" + tag)
                        .header(HttpHeaders.AUTHORIZATION, hrToken))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("PROFILE_FILE_NOT_FOUND"));

        // Neo4j 훅이 런타임 예외를 던져도 200 반환 및 PostgreSQL 재투영 커밋 유지
        String activeFileId = seedProfileFile(empId, 3, "COMPLETED", true, hr.id());
        seedJob(activeFileId, 1, "SUCCEEDED", "SYNCED", 1, 1, null, Instant.now());
        seedSourceRow(activeFileId, empId, 1, "프로필", "경력 및 직무 전문성 요약",
                """
                {"총 경력": "10.5년", "근속 연수": "5.0년"}
                """);

        doThrow(new RuntimeException("Neo4j unavailable"))
                .when(confirmedCareerHook).onCareerConfirmed(any(ConfirmedCareerHook.ConfirmedCareerEvent.class));

        mockMvc.perform(post("/api/v1/profile-files/{fileId}/reproject", activeFileId)
                        .header(HttpHeaders.AUTHORIZATION, hrToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.fileId").value(activeFileId));

        BigDecimal totalYears = jdbcTemplate.queryForObject(
                "SELECT total_years FROM profile_career WHERE employee_id = ?", BigDecimal.class, empId
        );
        assertThat(totalYears).isEqualByComparingTo("10.5");
    }

    private String seedSourceRow(
            String fileId, String employeeId, int line, String section, String subsection, String cellsJson
    ) {
        String id = "sr-" + UUID.randomUUID();
        jdbcTemplate.update("""
                INSERT INTO source_row (id, file_id, employee_id, section, subsection, line, cells)
                VALUES (?, ?, ?, ?, ?, ?, ?::jsonb)
                """, id, fileId, employeeId, section, subsection, line, cellsJson);
        return id;
    }

    private String seedConfirmedDecision(
            String jobId, String sourceRowId, String sourceField, String rawText, String entityType, String standardId
    ) {
        String id = "dec-" + UUID.randomUUID();
        jdbcTemplate.update("""
                INSERT INTO decision_log (
                    id, job_id, source_row_id, mention_id, source_field, fragment_index,
                    raw_text, entity_type, standard_id, status, method, confidence,
                    initial_model_decision, model_version, candidate_ids, mention_payload, is_latest
                )
                VALUES (
                    ?, ?, ?, ?, ?, 0,
                    ?, ?, ?, 'AUTO_CONFIRMED', 'JEV', 0.99,
                    'AUTO_CONFIRMED', 'test-1.0', '[]'::jsonb, '{}'::jsonb, TRUE
                )
                """, id, jobId, sourceRowId, "m-" + UUID.randomUUID(), sourceField, rawText, entityType, standardId);
        return id;
    }

    private static String nextId(String prefix) {
        return prefix + TEST_ID_SEQ.incrementAndGet();
    }

    private User createUser(Role role, String name) {
        return userRepository.insert(
                "gs-" + UUID.randomUUID() + "@sk.com",
                "$2a$10$dummyhashdummyhashdummyhashdummyhashdummyhashdummyha",
                name,
                role,
                null
        );
    }

    private String bearer(User user) {
        return "Bearer " + accessTokenIssuer.issue(user);
    }

    private void seedEmployee(String employeeId, String displayName) {
        jdbcTemplate.update(
                "INSERT INTO employee (id, display_name) VALUES (?, ?) ON CONFLICT (id) DO NOTHING",
                employeeId, displayName
        );
    }

    private String seedProfileFile(String employeeId, int version, String status, boolean isActive, long uploadedBy) {
        String fileId = "pf-" + UUID.randomUUID().toString().substring(0, 12);
        String sha = (UUID.randomUUID().toString() + UUID.randomUUID()).replace("-", "");
        jdbcTemplate.update("""
                INSERT INTO profile_file (
                    id, employee_id, input_kind, file_name, storage_path,
                    sha256, version, status, is_active, uploaded_by, uploaded_at
                )
                VALUES (?, ?, 'MARKDOWN', ?, ?, ?, ?, ?, ?, ?, NOW())
                """,
                fileId, employeeId, employeeId + "-v" + version + ".md",
                "profiles/" + employeeId + "/" + fileId + ".md", sha, version, status, isActive, uploadedBy
        );
        return fileId;
    }

    private String seedJob(
            String fileId,
            int attempt,
            String status,
            String graphSyncStatus,
            int targetRevision,
            int appliedRevision,
            String errorMessage,
            Instant graphSyncUpdatedAt
    ) {
        String jobId = "pj-" + UUID.randomUUID().toString().substring(0, 12);
        jdbcTemplate.update("""
                INSERT INTO processing_job (
                    id, file_id, attempt, status, graph_sync_status,
                    deadline_at, graph_target_revision, graph_applied_revision,
                    graph_sync_error, graph_sync_updated_at, started_at, finished_at
                )
                VALUES (?, ?, ?, ?, ?, NOW() + INTERVAL '10 minutes', ?, ?, ?, ?, NOW(), NOW())
                """,
                jobId, fileId, attempt, status, graphSyncStatus,
                targetRevision, appliedRevision, errorMessage,
                graphSyncUpdatedAt == null ? null : Timestamp.from(graphSyncUpdatedAt)
        );
        return jobId;
    }

    private static String uniqueTag() {
        return UUID.randomUUID().toString().replace("-", "").substring(0, 8);
    }
}
