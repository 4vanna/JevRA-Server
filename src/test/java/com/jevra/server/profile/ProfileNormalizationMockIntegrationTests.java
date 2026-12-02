package com.jevra.server.profile;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import com.jevra.server.TestcontainersConfiguration;
import com.jevra.server.ai.AiNormalizeClient;
import com.jevra.server.ai.AiNormalizeProperties;
import com.jevra.server.ai.AiNormalizeResult;
import com.jevra.server.ai.MockAiNormalizeClient;
import com.jevra.server.ai.dto.AiNormalizeRequest;
import com.jevra.server.auth.AccessTokenIssuer;
import com.jevra.server.profile.dto.ProfileFileUploadResponse;
import com.jevra.server.profile.storage.ProfileFileStorage;
import com.jevra.server.user.Role;
import com.jevra.server.user.User;
import com.jevra.server.user.UserRepository;
import jakarta.validation.Validator;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.transaction.support.TransactionTemplate;

@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
class ProfileNormalizationMockIntegrationTests {

    @Autowired
    MockMvc mockMvc;

    @Autowired
    AccessTokenIssuer accessTokenIssuer;

    @Autowired
    UserRepository userRepository;

    @Autowired
    ProfileFileService profileFileService;

    @Autowired
    ProfileFileRepository profileFileRepository;

    @Autowired
    ProfileFileStorage storage;

    @Autowired
    ProfileNormalizationService normalizationService;

    @Autowired
    AiNormalizeClient aiNormalizeClient;

    @Autowired
    AiNormalizeProperties aiNormalizeProperties;

    @Autowired
    TransactionTemplate transactionTemplate;

    @Autowired
    ObjectProvider<ProfileNormalizationResultHandler> resultHandlerProvider;

    @Autowired
    Validator validator;

    @Autowired
    JdbcTemplate jdbcTemplate;

    private User createUser(Role role, String employeeId) {
        String suffix = UUID.randomUUID().toString().substring(0, 8);
        return userRepository.insert(
                role.name().toLowerCase() + "-norm-" + suffix + "@sk.com",
                "bcrypt-hash",
                role.name() + "-" + suffix,
                role,
                employeeId
        );
    }

    private String bearerFor(User user) {
        return "Bearer " + accessTokenIssuer.issue(user);
    }

    private static String uniqueEmpId(String prefix) {
        return prefix + UUID.randomUUID().toString().substring(0, 8);
    }

    @Test
    void Mock_모드에서_업로드후_비동기로_REVIEW_REQUIRED와_COMPLETED로_정상_전이된다() throws Exception {
        assertThat(aiNormalizeClient).isInstanceOf(MockAiNormalizeClient.class);

        String empId = uniqueEmpId("MOCK_");
        User hr = createUser(Role.HR, empId);
        String hrToken = bearerFor(hr);

        // 1) 기본 Mock 업로드 -> 202(QUEUED) 후 REVIEW_REQUIRED로 전이
        byte[] reviewMd = ("# 구성원 " + empId + "\n- 역할: InfraSA\n").getBytes(StandardCharsets.UTF_8);
        MvcResult uploadReview = mockMvc.perform(multipart("/api/v1/profile-files")
                        .file(new MockMultipartFile("file", "review.md", "text/markdown", reviewMd))
                        .header(HttpHeaders.AUTHORIZATION, hrToken))
                .andExpect(status().isAccepted())
                .andExpect(jsonPath("$.status").value("QUEUED"))
                .andReturn();
        String reviewFileId = JsonPath.read(uploadReview.getResponse().getContentAsString(), "$.fileId");
        String reviewJobId = JsonPath.read(uploadReview.getResponse().getContentAsString(), "$.latestJobId");

        awaitFileStatus(reviewFileId, "REVIEW_REQUIRED");

        mockMvc.perform(get("/api/v1/profile-files/" + reviewFileId)
                        .header(HttpHeaders.AUTHORIZATION, hrToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("REVIEW_REQUIRED"))
                .andExpect(jsonPath("$.isActive").value(false))
                .andExpect(jsonPath("$.autoRetryCount").value(0))
                .andExpect(jsonPath("$.failure").doesNotExist());

        Map<String, Object> reviewJob = jdbcTemplate.queryForMap(
                "SELECT status, model_version, result_payload_sha256, started_at, finished_at FROM processing_job WHERE id = ?",
                reviewJobId
        );
        assertThat(reviewJob.get("status")).isEqualTo("SUCCEEDED");
        assertThat(reviewJob.get("model_version")).isEqualTo("mock-1.0.0");
        assertThat((String) reviewJob.get("result_payload_sha256")).hasSize(64);
        assertThat(reviewJob.get("started_at")).isNotNull();
        assertThat(reviewJob.get("finished_at")).isNotNull();

        // 2) [MOCK_COMPLETED] 포함 업로드 -> COMPLETED + is_active=true
        byte[] completedMdV2 = ("# 구성원 " + empId + "\n" + MockAiNormalizeClient.COMPLETED_MARKER + "\n- v2\n")
                .getBytes(StandardCharsets.UTF_8);
        MvcResult uploadV2 = mockMvc.perform(multipart("/api/v1/profile-files")
                        .file(new MockMultipartFile("file", "completed_v2.md", "text/markdown", completedMdV2))
                        .header(HttpHeaders.AUTHORIZATION, hrToken))
                .andExpect(status().isAccepted())
                .andExpect(jsonPath("$.version").value(2))
                .andReturn();
        String completedFileIdV2 = JsonPath.read(uploadV2.getResponse().getContentAsString(), "$.fileId");

        awaitFileStatus(completedFileIdV2, "COMPLETED");
        mockMvc.perform(get("/api/v1/profile-files/" + completedFileIdV2)
                        .header(HttpHeaders.AUTHORIZATION, hrToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("COMPLETED"))
                .andExpect(jsonPath("$.isActive").value(true));

        // 3) 컨트롤러 밖 서비스 메서드(registerMarkdownFile) 직접 호출 (#81 팀장 HR 전송 재사용 경로)
        byte[] completedMdV3 = ("# 구성원 " + empId + "\n" + MockAiNormalizeClient.COMPLETED_MARKER + "\n- v3\n")
                .getBytes(StandardCharsets.UTF_8);
        ProfileFileUploadResponse directResponse = profileFileService.registerMarkdownFile(
                empId,
                "approved_v3.md",
                completedMdV3,
                hr.id()
        );
        assertThat(directResponse.version()).isEqualTo(3);
        assertThat(directResponse.status()).isEqualTo(ProfileFileStatus.QUEUED);

        awaitFileStatus(directResponse.fileId(), "COMPLETED");

        // 최신 완료 버전(v3)만 활성(is_active=true)이고 이전 활성(v2)은 비활성화된다
        Boolean v2Active = jdbcTemplate.queryForObject(
                "SELECT is_active FROM profile_file WHERE id = ?", Boolean.class, completedFileIdV2);
        Boolean v3Active = jdbcTemplate.queryForObject(
                "SELECT is_active FROM profile_file WHERE id = ?", Boolean.class, directResponse.fileId());
        assertThat(v2Active).isFalse();
        assertThat(v3Active).isTrue();
    }

    @Test
    void Mock_fixture_응답은_요청_식별자를_반영하고_계약을_만족하며_기본_설정값이_합의기준과_일치한다() {
        AiNormalizeProperties defaults = new AiNormalizeProperties(null, null, null, null, null, null, null, null, null);
        assertThat(defaults.isReal()).isTrue();
        assertThat(defaults.connectTimeout()).isEqualTo(Duration.ofSeconds(5));
        assertThat(defaults.readTimeout()).isEqualTo(Duration.ofSeconds(30));
        assertThat(defaults.maxAutoRetries()).isEqualTo(1);

        AiNormalizeResult reviewResult = aiNormalizeClient.normalize(
                new AiNormalizeRequest("file-check-1", "EMP-CHECK-1", "# 일반 경력")
        );
        assertThat(validator.validate(reviewResult.response())).isEmpty();
        assertThat(reviewResult.response().fileId()).isEqualTo("file-check-1");
        assertThat(reviewResult.response().memberId()).isEqualTo("EMP-CHECK-1");
        assertThat(reviewResult.response().resolveFileStatus()).isEqualTo(ProfileFileStatus.REVIEW_REQUIRED);

        AiNormalizeResult completedResult = aiNormalizeClient.normalize(
                new AiNormalizeRequest("file-check-2", "EMP-CHECK-2", "# 경력 " + MockAiNormalizeClient.COMPLETED_MARKER)
        );
        assertThat(validator.validate(completedResult.response())).isEmpty();
        assertThat(completedResult.response().fileId()).isEqualTo("file-check-2");
        assertThat(completedResult.response().memberId()).isEqualTo("EMP-CHECK-2");
        assertThat(completedResult.response().resolveFileStatus()).isEqualTo(ProfileFileStatus.COMPLETED);
    }

    @Test
    void 마감시각이_지난_QUEUED와_RUNNING_작업만_DEADLINE_EXCEEDED로_정리하고_미만료_RUNNING은_유지한다() {
        String empId = uniqueEmpId("EXP_");
        User hr = createUser(Role.HR, empId);
        jdbcTemplate.update("INSERT INTO employee (id, display_name) VALUES (?, ?) ON CONFLICT DO NOTHING", empId, empId);

        String expiredRunningFileId = "file-exp-run-" + UUID.randomUUID().toString().substring(0, 8);
        String expiredRunningJobId = "job-exp-run-" + UUID.randomUUID().toString().substring(0, 8);
        String expiredQueuedFileId = "file-exp-q-" + UUID.randomUUID().toString().substring(0, 8);
        String expiredQueuedJobId = "job-exp-q-" + UUID.randomUUID().toString().substring(0, 8);
        String activeRunningFileId = "file-act-run-" + UUID.randomUUID().toString().substring(0, 8);
        String activeRunningJobId = "job-act-run-" + UUID.randomUUID().toString().substring(0, 8);
        String succeededFileId = "file-done-" + UUID.randomUUID().toString().substring(0, 8);
        String succeededJobId = "job-done-" + UUID.randomUUID().toString().substring(0, 8);

        // 1) 마감 경과 RUNNING
        insertRawFileAndJob(expiredRunningFileId, expiredRunningJobId, empId, 1, "PROCESSING", "RUNNING",
                "path/exp-run.md", "NOW() - INTERVAL '1 minute'", hr.id());
        // 2) 마감 경과 QUEUED
        insertRawFileAndJob(expiredQueuedFileId, expiredQueuedJobId, empId, 2, "QUEUED", "QUEUED",
                "path/exp-q.md", "NOW() - INTERVAL '1 minute'", hr.id());
        // 3) 마감 전 RUNNING (롤링 배포 중 구 파드가 처리 중인 작업)
        insertRawFileAndJob(activeRunningFileId, activeRunningJobId, empId, 3, "PROCESSING", "RUNNING",
                "path/act-run.md", "NOW() + INTERVAL '10 minutes'", hr.id());
        // 4) 이미 완료된 작업 (마감 지났더라도 건드리지 않음)
        insertRawFileAndJob(succeededFileId, succeededJobId, empId, 4, "COMPLETED", "SUCCEEDED",
                "path/done.md", "NOW() - INTERVAL '5 minutes'", hr.id());

        int expired = normalizationService.failExpiredJobs();
        assertThat(expired).isGreaterThanOrEqualTo(2);

        for (String jobId : java.util.List.of(expiredRunningJobId, expiredQueuedJobId)) {
            Map<String, Object> job = jdbcTemplate.queryForMap("""
                    SELECT status, failure_stage, failure_code, failure_message, failure_retryable, finished_at
                    FROM processing_job WHERE id = ?
                    """, jobId);
            assertThat(job.get("status")).isEqualTo("FAILED");
            assertThat(job.get("failure_stage")).isNull();
            assertThat(job.get("failure_code")).isEqualTo(ProfileNormalizationService.DEADLINE_EXCEEDED_CODE);
            assertThat(job.get("failure_message")).isEqualTo(ProfileNormalizationService.DEADLINE_EXCEEDED_MESSAGE);
            assertThat(job.get("failure_retryable")).isEqualTo(true);
            assertThat(job.get("finished_at")).isNotNull();
        }
        assertThat(fileStatus(expiredRunningFileId)).isEqualTo("FAILED");
        assertThat(fileStatus(expiredQueuedFileId)).isEqualTo("FAILED");

        // 롤링 배포 중 구 파드가 처리 중인 미만료 RUNNING 작업은 건드리지 않는다
        assertThat(jobStatus(activeRunningJobId)).isEqualTo("RUNNING");
        assertThat(fileStatus(activeRunningFileId)).isEqualTo("PROCESSING");

        // 이미 SUCCEEDED인 작업도 그대로 유지된다
        assertThat(jobStatus(succeededJobId)).isEqualTo("SUCCEEDED");
        assertThat(fileStatus(succeededFileId)).isEqualTo("COMPLETED");
    }

    @Test
    void 기동시_미만료_QUEUED_작업은_재등록되어_완료되고_저장소_일시오류는_재시도_가능으로_기록된다() throws Exception {
        String empId = uniqueEmpId("REQ_");
        User hr = createUser(Role.HR, empId);
        jdbcTemplate.update("INSERT INTO employee (id, display_name) VALUES (?, ?) ON CONFLICT DO NOTHING", empId, empId);

        // 1) 재시작으로 메모리 대기열에서 유실된 미만료 QUEUED 작업 -> requeuePendingJobs()로 정상 완료
        String queuedFileId = "file-requeue-" + UUID.randomUUID().toString().substring(0, 8);
        String queuedJobId = "job-requeue-" + UUID.randomUUID().toString().substring(0, 8);
        String savedPath = storage.save(
                empId,
                queuedFileId,
                ("# 재등록 테스트 " + MockAiNormalizeClient.COMPLETED_MARKER).getBytes(StandardCharsets.UTF_8)
        );
        insertRawFileAndJob(queuedFileId, queuedJobId, empId, 1, "QUEUED", "QUEUED",
                savedPath, "NOW() + INTERVAL '10 minutes'", hr.id());

        int requeued = normalizationService.requeuePendingJobs();
        assertThat(requeued).isGreaterThanOrEqualTo(1);
        awaitFileStatus(queuedFileId, "COMPLETED");
        assertThat(jobStatus(queuedJobId)).isEqualTo("SUCCEEDED");

        // 2) 일시적 스토리지 오류(S3 장애 등) -> STORAGE_READ_FAILED, retryable=true
        ProfileFileStorage failingStorage = new ProfileFileStorage() {
            @Override
            public String save(String employeeId, String fileId, byte[] content) {
                throw new UnsupportedOperationException();
            }

            @Override
            public byte[] load(String storageKey) {
                throw new IllegalStateException("S3 temporary 503");
            }

            @Override
            public void delete(String storageKey) {
                throw new UnsupportedOperationException();
            }
        };
        ProfileNormalizationService transientErrorService = new ProfileNormalizationService(
                profileFileRepository,
                failingStorage,
                aiNormalizeClient,
                aiNormalizeProperties,
                transactionTemplate,
                resultHandlerProvider
        );
        try {
            String transientFileId = "file-s3err-" + UUID.randomUUID().toString().substring(0, 8);
            String transientJobId = "job-s3err-" + UUID.randomUUID().toString().substring(0, 8);
            insertRawFileAndJob(transientFileId, transientJobId, empId, 2, "QUEUED", "QUEUED",
                    savedPath, "NOW() + INTERVAL '10 minutes'", hr.id());

            transientErrorService.executeNormalization(transientFileId, transientJobId);

            Map<String, Object> transientJob = jdbcTemplate.queryForMap(
                    "SELECT status, failure_stage, failure_code, failure_retryable FROM processing_job WHERE id = ?",
                    transientJobId
            );
            assertThat(transientJob.get("status")).isEqualTo("FAILED");
            assertThat(transientJob.get("failure_stage")).isEqualTo("SAVE");
            assertThat(transientJob.get("failure_code")).isEqualTo("STORAGE_READ_FAILED");
            assertThat(transientJob.get("failure_retryable")).isEqualTo(true);
            assertThat(fileStatus(transientFileId)).isEqualTo("FAILED");
        } finally {
            transientErrorService.shutdown();
        }

        // 3) 파일 자체가 없는 경우(ProfileFileNotFoundException) -> STORAGE_READ_FAILED, retryable=false
        String missingFileId = "file-missing-" + UUID.randomUUID().toString().substring(0, 8);
        String missingJobId = "job-missing-" + UUID.randomUUID().toString().substring(0, 8);
        insertRawFileAndJob(missingFileId, missingJobId, empId, 3, "QUEUED", "QUEUED",
                "jevra-profile-files/" + empId + "/" + missingFileId + ".md",
                "NOW() + INTERVAL '10 minutes'", hr.id());

        normalizationService.executeNormalization(missingFileId, missingJobId);

        Map<String, Object> missingJob = jdbcTemplate.queryForMap(
                "SELECT status, failure_stage, failure_code, failure_retryable FROM processing_job WHERE id = ?",
                missingJobId
        );
        assertThat(missingJob.get("status")).isEqualTo("FAILED");
        assertThat(missingJob.get("failure_stage")).isEqualTo("SAVE");
        assertThat(missingJob.get("failure_code")).isEqualTo("STORAGE_READ_FAILED");
        assertThat(missingJob.get("failure_retryable")).isEqualTo(false);
        assertThat(fileStatus(missingFileId)).isEqualTo("FAILED");
    }

    private void insertRawFileAndJob(
            String fileId,
            String jobId,
            String empId,
            int version,
            String fileStatus,
            String jobStatus,
            String storagePath,
            String deadlineSqlExpr,
            long uploadedBy
    ) {
        String sha = String.format("%064x", Math.abs((fileId + version).hashCode()));
        jdbcTemplate.update("""
                INSERT INTO profile_file (id, employee_id, input_kind, file_name, storage_path, sha256, version, status, is_active, uploaded_by)
                VALUES (?, ?, 'MARKDOWN', ?, ?, ?, ?, ?, FALSE, ?)
                """, fileId, empId, fileId + ".md", storagePath, sha, version, fileStatus, uploadedBy);
        jdbcTemplate.update("""
                INSERT INTO processing_job (id, file_id, attempt, auto_retry_count, status, graph_sync_status, deadline_at)
                VALUES (?, ?, 1, 0, ?, 'NOT_REQUESTED', """ + deadlineSqlExpr + ")",
                jobId, fileId, jobStatus);
    }

    private String fileStatus(String fileId) {
        return jdbcTemplate.queryForObject("SELECT status FROM profile_file WHERE id = ?", String.class, fileId);
    }

    private String jobStatus(String jobId) {
        return jdbcTemplate.queryForObject("SELECT status FROM processing_job WHERE id = ?", String.class, jobId);
    }

    private void awaitFileStatus(String fileId, String expectedStatus) throws InterruptedException {
        long deadline = System.nanoTime() + Duration.ofSeconds(10).toNanos();
        String lastStatus = null;
        while (System.nanoTime() < deadline) {
            lastStatus = fileStatus(fileId);
            if (expectedStatus.equals(lastStatus)) {
                return;
            }
            Thread.sleep(20);
        }
        assertThat(lastStatus).as("파일(%s) 상태가 %s로 전이되지 않음", fileId, expectedStatus)
                .isEqualTo(expectedStatus);
    }
}
