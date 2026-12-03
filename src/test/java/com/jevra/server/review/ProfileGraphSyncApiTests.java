package com.jevra.server.review;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jevra.server.TestcontainersConfiguration;
import com.jevra.server.auth.AccessTokenIssuer;
import com.jevra.server.user.Role;
import com.jevra.server.user.User;
import com.jevra.server.user.UserRepository;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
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
 * #107 (JEV-167) API-025·026 경력 파일 Neo4j 그래프 반영 상태 조회 및 실패 재시도 통합 테스트.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
class ProfileGraphSyncApiTests {

    @Autowired
    MockMvc mockMvc;

    @Autowired
    AccessTokenIssuer accessTokenIssuer;

    @Autowired
    UserRepository userRepository;

    @Autowired
    JdbcTemplate jdbcTemplate;

    @MockitoSpyBean
    ConfirmedCareerHook confirmedCareerHook;

    @Test
    void 미인증은_401이고_비_HR_역할은_403으로_차단된다() throws Exception {
        mockMvc.perform(get("/api/v1/profile-files/file-any/graph-sync"))
                .andExpect(status().isUnauthorized());
        mockMvc.perform(post("/api/v1/profile-files/file-any/graph-sync-retries"))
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

        // 3) 이미 SYNCED / RUNNING / SUPERSEDED 상태인 활성 확정 파일
        int version = 3;
        for (String blockedStatus : List.of("SYNCED", "RUNNING", "SUPERSEDED")) {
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
