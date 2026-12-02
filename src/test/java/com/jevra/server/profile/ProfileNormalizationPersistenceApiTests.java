package com.jevra.server.profile;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import com.jevra.server.TestcontainersConfiguration;
import com.jevra.server.ai.AiNormalizeClient;
import com.jevra.server.ai.AiNormalizeProperties;
import com.jevra.server.ai.dto.AiNormalizeResponse;
import com.jevra.server.auth.AccessTokenIssuer;
import com.jevra.server.profile.storage.ProfileFileStorage;
import com.jevra.server.user.Role;
import com.jevra.server.user.User;
import com.jevra.server.user.UserRepository;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.InputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BiFunction;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.core.io.ClassPathResource;
import org.springframework.http.HttpHeaders;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * #64 (JEV-134) 통합 검증:
 * <ul>
 *   <li>AI 정규화 결과 단일 트랜잭션 영속화({@code source_row}/{@code decision_log}/{@code review_cluster}) 및 롤백</li>
 *   <li>8종 묶음 검토 대상({@code MEMBER_SKILL}/{@code SKILLSET} 문맥 분리 포함) vs 3종 비클러스터링({@code TEAM}/{@code PROJECT}/{@code CLIENT})</li>
 *   <li>API-020 실시간 {@code summary}, API-023 {@code /rows}, API-024 {@code /decisions}(기본 전체 반환 + 선택 페이지네이션 + {@code suggestions}) 및 역할별 범위</li>
 *   <li>API-022 {@code POST /processing-jobs} 실패 재처리({@code FAILED} 전용, {@code 409 CLIENT_JOB_CONFLICT}, {@code 400 REPROCESS_NOT_RETRYABLE}) 및 append-only 이력 체인</li>
 * </ul>
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class ProfileNormalizationPersistenceApiTests {

    private record FakeResponse(int status, String body) {
    }

    private static final HttpServer FAKE_AI;
    private static final AtomicInteger CALL_COUNTER = new AtomicInteger();
    private static final AtomicReference<BiFunction<Integer, String, FakeResponse>> HANDLER =
            new AtomicReference<>((callNum, reqBody) -> new FakeResponse(200, "{}"));

    static {
        try {
            FAKE_AI = HttpServer.create(new InetSocketAddress("localhost", 0), 0);
            FAKE_AI.createContext("/", exchange -> {
                String requestBody = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
                int callNum = CALL_COUNTER.incrementAndGet();
                FakeResponse response = HANDLER.get().apply(callNum, requestBody);
                byte[] bytes = response.body().getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().set("Content-Type", "application/json");
                try {
                    exchange.sendResponseHeaders(response.status(), bytes.length);
                    try (var out = exchange.getResponseBody()) {
                        out.write(bytes);
                    }
                } catch (IOException ignored) {
                    // ignore closed client connections
                }
            });
            FAKE_AI.setExecutor(Executors.newCachedThreadPool());
            FAKE_AI.start();
        } catch (IOException e) {
            throw new RuntimeException(e);
        }
    }

    @DynamicPropertySource
    static void registerProperties(DynamicPropertyRegistry registry) {
        registry.add("ai.server-url", () -> "http://localhost:" + FAKE_AI.getAddress().getPort());
        registry.add("jevra.ai.normalize.mode", () -> "real");
        registry.add("jevra.ai.normalize.connect-timeout", () -> "2s");
        registry.add("jevra.ai.normalize.read-timeout", () -> "5s");
        registry.add("jevra.ai.normalize.max-auto-retries", () -> "0");
    }

    @AfterAll
    static void stopServer() {
        FAKE_AI.stop(0);
    }

    @BeforeEach
    void resetServer() {
        CALL_COUNTER.set(0);
        HANDLER.set((callNum, reqBody) -> new FakeResponse(200, "{}"));
    }

    @Autowired
    MockMvc mockMvc;

    @Autowired
    JdbcTemplate jdbcTemplate;

    @Autowired
    UserRepository userRepository;

    @Autowired
    AccessTokenIssuer accessTokenIssuer;

    @Autowired
    ObjectMapper objectMapper;

    @Autowired
    ProfileFileRepository profileFileRepository;

    @Autowired
    ProfileFileStorage profileFileStorage;

    @Autowired
    AiNormalizeClient aiNormalizeClient;

    @Autowired
    AiNormalizeProperties aiNormalizeProperties;

    @Autowired
    TransactionTemplate transactionTemplate;

    @Autowired
    ProfileNormalizationResultPersister resultPersister;

    @Test
    void 정규화_결과가_영속화되고_클러스터_그룹핑과_조회_API_및_역할별_접근범위가_동작한다() throws Exception {
        String hrToken = bearerFor(Role.HR, null);
        String pmToken = bearerFor(Role.PM, null);

        String leadEmpId = uniqueEmpId("LEAD_");
        String empA = uniqueEmpId("EMPA_");
        String empB = uniqueEmpId("EMPB_");
        String leadToken = bearerFor(Role.TEAM_LEAD, leadEmpId);
        String empAToken = bearerFor(Role.EMPLOYEE, empA);
        String empBToken = bearerFor(Role.EMPLOYEE, empB);

        // 팀장 leadEmpId 소속 팀에 empA만 현재 활성 팀원으로 연결 (empB는 타 팀원)
        String teamId = "T8" + Math.abs(UUID.randomUUID().hashCode() % 90000 + 10000);
        jdbcTemplate.update("INSERT INTO employee (id, display_name) VALUES (?, ?) ON CONFLICT DO NOTHING", leadEmpId, "팀장");
        jdbcTemplate.update("INSERT INTO employee (id, display_name) VALUES (?, ?) ON CONFLICT DO NOTHING", empA, "구성원A");
        jdbcTemplate.update("INSERT INTO employee (id, display_name) VALUES (?, ?) ON CONFLICT DO NOTHING", empB, "구성원B");
        jdbcTemplate.update("INSERT INTO team (id, name, leader_employee_id) VALUES (?, ?, ?)", teamId, "플랫폼팀-" + teamId, leadEmpId);
        jdbcTemplate.update("""
                INSERT INTO organization_membership (id, employee_id, team_id, start_date, is_current, is_active)
                VALUES (?, ?, ?, DATE '2025-01-01', TRUE, TRUE)
                """, "om-" + UUID.randomUUID(), empA, teamId);

        String clusterSuffix = UUID.randomUUID().toString().replace("-", "").substring(0, 6);
        String sharedRoleKey = "infrasa" + clusterSuffix;
        String sharedRoleRawA = "InfraSA-" + clusterSuffix;
        String sharedRoleRawB = "인프라SA-" + clusterSuffix;

        // Fake AI: 요청의 fileId/memberId에 맞춰 3개 행 + 6개 판정(AUTO 2 + HR 4, 그 중 2개는 비클러스터링 TEAM/PROJECT) 반환
        HANDLER.set((callNum, reqBody) -> {
            JsonNode req = objectMapper.readTree(reqBody);
            String fileId = req.get("fileId").asString();
            String memberId = req.get("memberId").asString();
            String rawRole = empA.equals(memberId) ? sharedRoleRawA : sharedRoleRawB;
            return new FakeResponse(200, buildRichReviewResponse(fileId, memberId, rawRole, sharedRoleKey, clusterSuffix));
        });

        // 1) empA 업로드 -> REVIEW_REQUIRED 완료 대기
        String fileA = uploadFor(hrToken, empA, "# 경력A " + clusterSuffix);
        String detailA = awaitFileStatus(hrToken, fileA, "REVIEW_REQUIRED");

        // API-020: 실시간 summary 집계 검증 (AUTO=2, REVIEW_REQUIRED=4, HR_CONFIRMED=0, EXCLUDED=0)
        assertThat((Integer) JsonPath.read(detailA, "$.summary.autoConfirmed")).isEqualTo(2);
        assertThat((Integer) JsonPath.read(detailA, "$.summary.reviewRequired")).isEqualTo(4);
        assertThat((Integer) JsonPath.read(detailA, "$.summary.hrConfirmed")).isEqualTo(0);
        assertThat((Integer) JsonPath.read(detailA, "$.summary.excluded")).isEqualTo(0);

        // 2) empB 업로드 (동일 cluster_key로 묶이는지 검증)
        String fileB = uploadFor(hrToken, empB, "# 경력B " + clusterSuffix);
        awaitFileStatus(hrToken, fileB, "REVIEW_REQUIRED");

        // review_cluster 검증:
        // - ROLE(sharedRoleKey): empA + empB 2명, 2건으로 묶임
        Map<String, Object> roleCluster = jdbcTemplate.queryForMap("""
                SELECT id, entity_type, cluster_key, mention_count, employee_count, status
                FROM review_cluster
                WHERE entity_type = 'ROLE' AND cluster_key = ?
                """, sharedRoleKey);
        assertThat(roleCluster.get("mention_count")).isEqualTo(2);
        assertThat(roleCluster.get("employee_count")).isEqualTo(2);
        assertThat(roleCluster.get("status")).isEqualTo("PENDING");
        String roleClusterId = (String) roleCluster.get("id");

        // - CERTIFICATION(CERT_NAME -> DB CERTIFICATION 변환)도 클러스터링 대상
        Integer certClusterCount = jdbcTemplate.queryForObject("""
                SELECT mention_count
                FROM review_cluster
                WHERE entity_type = 'CERTIFICATION' AND cluster_key = ?
                """, Integer.class, "customcert" + clusterSuffix);
        assertThat(certClusterCount).isEqualTo(2);

        // - TEAM / PROJECT 는 비클러스터링(review_cluster_id IS NULL) 확인
        Integer nonClusterableWithCluster = jdbcTemplate.queryForObject("""
                SELECT COUNT(*)
                FROM decision_log dl
                JOIN source_row sr ON sr.id = dl.source_row_id
                WHERE sr.file_id = ?
                  AND dl.entity_type IN ('TEAM', 'PROJECT', 'CLIENT')
                  AND dl.review_cluster_id IS NOT NULL
                """, Integer.class, fileA);
        assertThat(nonClusterableWithCluster).isZero();

        // mention_payload(JSONB) 보존 확인
        String storedMentionPayload = jdbcTemplate.queryForObject("""
                SELECT dl.mention_payload::text
                FROM decision_log dl
                JOIN source_row sr ON sr.id = dl.source_row_id
                WHERE sr.file_id = ? AND dl.entity_type = 'ROLE'
                LIMIT 1
                """, String.class, fileA);
        assertThat(storedMentionPayload).contains(sharedRoleKey).contains("evidenceSentence");

        // 3) API-023: GET /api/v1/profile-files/{fileId}/rows (전체 + section 필터 + decisionCount/pendingReviewCount)
        MvcResult rowsResult = mockMvc.perform(get("/api/v1/profile-files/" + fileA + "/rows")
                        .header(HttpHeaders.AUTHORIZATION, hrToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.fileId").value(fileA))
                .andExpect(jsonPath("$.employeeId").value(empA))
                .andExpect(jsonPath("$.totalElements").value(3))
                .andExpect(jsonPath("$.items[0].line").value(10))
                .andExpect(jsonPath("$.items[0].section").value("project"))
                .andExpect(jsonPath("$.items[0].decisionCount").value(3))
                .andExpect(jsonPath("$.items[0].pendingReviewCount").value(2))
                .andExpect(jsonPath("$.items[0].cells.프로젝트명").value("신규 클라우드 전환"))
                .andExpect(jsonPath("$.items[1].line").value(20))
                .andExpect(jsonPath("$.items[1].section").value("assignment"))
                .andExpect(jsonPath("$.items[2].line").value(30))
                .andExpect(jsonPath("$.items[2].section").value("certification"))
                .andReturn();

        String row30Id = JsonPath.read(rowsResult.getResponse().getContentAsString(), "$.items[2].sourceRowId");

        // section 필터
        mockMvc.perform(get("/api/v1/profile-files/" + fileA + "/rows")
                        .param("section", "certification")
                        .header(HttpHeaders.AUTHORIZATION, pmToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalElements").value(1))
                .andExpect(jsonPath("$.items[0].sourceRowId").value(row30Id));

        // 4) API-024: GET /api/v1/profile-files/{fileId}/decisions (다조건 필터 + CERT_NAME 별칭 + standardName 조인)
        mockMvc.perform(get("/api/v1/profile-files/" + fileA + "/decisions")
                        .header(HttpHeaders.AUTHORIZATION, hrToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalElements").value(6));

        // status=REVIEW_REQUIRED & entityType=ROLE -> reviewClusterId + suggestions + hrReason + evidenceSentence 확인
        mockMvc.perform(get("/api/v1/profile-files/" + fileA + "/decisions")
                        .param("status", "REVIEW_REQUIRED")
                        .param("entityType", "ROLE")
                        .header(HttpHeaders.AUTHORIZATION, hrToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalElements").value(1))
                .andExpect(jsonPath("$.items[0].reviewClusterId").value(roleClusterId))
                .andExpect(jsonPath("$.items[0].hrReason").value("LOW_CONFIDENCE"))
                .andExpect(jsonPath("$.items[0].method").value("JEV"))
                .andExpect(jsonPath("$.items[0].suggestions[0].standardId").value("R05"))
                .andExpect(jsonPath("$.items[0].candidates").doesNotExist())
                .andExpect(jsonPath("$.items[0].evidenceSentence").value("역할: " + sharedRoleRawA));

        // entityType=CERT_NAME(AI 와이어명)도 CERTIFICATION으로 정상 조회
        mockMvc.perform(get("/api/v1/profile-files/" + fileA + "/decisions")
                        .param("entityType", "CERT_NAME")
                        .header(HttpHeaders.AUTHORIZATION, hrToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalElements").value(2));

        // method=RULE & q=Java (standardName 조인 검증)
        mockMvc.perform(get("/api/v1/profile-files/" + fileA + "/decisions")
                        .param("method", "RULE")
                        .param("q", "Java")
                        .header(HttpHeaders.AUTHORIZATION, hrToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalElements").value(1))
                .andExpect(jsonPath("$.items[0].standardId").value("S001"))
                .andExpect(jsonPath("$.items[0].standardName").value("Java"));

        // 잘못된 entityType -> 400
        mockMvc.perform(get("/api/v1/profile-files/" + fileA + "/decisions")
                        .param("entityType", "UNKNOWN_TYPE")
                        .header(HttpHeaders.AUTHORIZATION, hrToken))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("CLIENT_VALIDATION_ERROR"));

        // 5) 역할별 접근 범위 (TEAM_LEAD: 팀원 empA 허용 / 타 팀원 empB 403, EMPLOYEE: 본인 허용 / 타인 403)
        mockMvc.perform(get("/api/v1/profile-files/" + fileA + "/rows").header(HttpHeaders.AUTHORIZATION, leadToken))
                .andExpect(status().isOk());
        mockMvc.perform(get("/api/v1/profile-files/" + fileA + "/decisions").header(HttpHeaders.AUTHORIZATION, leadToken))
                .andExpect(status().isOk());

        mockMvc.perform(get("/api/v1/profile-files/" + fileB + "/rows").header(HttpHeaders.AUTHORIZATION, leadToken))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("AUTH_FORBIDDEN"));
        mockMvc.perform(get("/api/v1/profile-files/" + fileB + "/decisions").header(HttpHeaders.AUTHORIZATION, leadToken))
                .andExpect(status().isForbidden());

        mockMvc.perform(get("/api/v1/profile-files/" + fileA + "/rows").header(HttpHeaders.AUTHORIZATION, empAToken))
                .andExpect(status().isOk());
        mockMvc.perform(get("/api/v1/profile-files/" + fileA + "/decisions").header(HttpHeaders.AUTHORIZATION, empAToken))
                .andExpect(status().isOk());
        mockMvc.perform(get("/api/v1/profile-files/" + fileA + "/rows").header(HttpHeaders.AUTHORIZATION, empBToken))
                .andExpect(status().isForbidden());
        mockMvc.perform(get("/api/v1/profile-files/" + fileA + "/decisions").header(HttpHeaders.AUTHORIZATION, empBToken))
                .andExpect(status().isForbidden());

        // 미존재 리소스 404
        mockMvc.perform(get("/api/v1/profile-files/file-does-not-exist/rows").header(HttpHeaders.AUTHORIZATION, hrToken))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("PROFILE_FILE_NOT_FOUND"));
    }

    @Test
    void API_022_재처리는_재시도_가능한_FAILED_파일만_허용하고_진행중_완료_재시도불가는_거부한다() throws Exception {
        String hrToken = bearerFor(Role.HR, null);
        String pmToken = bearerFor(Role.PM, null);
        String empId = uniqueEmpId("RETRY_");
        jdbcTemplate.update("INSERT INTO employee (id, display_name) VALUES (?, ?)", empId, "재처리대상");

        String suffix = UUID.randomUUID().toString().replace("-", "").substring(0, 6);
        String clusterKey = "retryrole" + suffix;

        // 1차 호출: 실행 중일 때 409 CLIENT_JOB_CONFLICT 확인 후, 500 실패 응답(retryable=true)으로 종료
        CountDownLatch inFlightStarted = new CountDownLatch(1);
        CountDownLatch releaseFirstCall = new CountDownLatch(1);
        HANDLER.set((callNum, reqBody) -> {
            JsonNode req = objectMapper.readTree(reqBody);
            String fileId = req.get("fileId").asString();
            String memberId = req.get("memberId").asString();
            if (callNum == 1) {
                inFlightStarted.countDown();
                try {
                    releaseFirstCall.await(5, TimeUnit.SECONDS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
                return new FakeResponse(500, "{\"detail\":\"temporary ai failure\"}");
            }
            if (callNum == 2) {
                // 2차 호출: REVIEW_REQUIRED (ROLE 미확정 1건 + SKILL 자동확정 1건)
                return new FakeResponse(200, buildSingleRowResponse(fileId, memberId, false, clusterKey));
            }
            if (callNum == 3) {
                // 3차 호출(별도 파일): 전원 AUTO -> COMPLETED
                return new FakeResponse(200, buildSingleRowResponse(fileId, memberId, true, clusterKey));
            }
            // 4차 호출(별도 파일): 422 파싱 불가 -> FAILED(failure_retryable = false)
            return new FakeResponse(422, "{\"detail\":\"invalid markdown table\"}");
        });

        String fileId = uploadFor(hrToken, empId, "# 재처리 테스트 " + suffix);
        assertThat(inFlightStarted.await(5, TimeUnit.SECONDS)).isTrue();

        // 비-HR(PM)은 403 거부
        mockMvc.perform(post("/api/v1/profile-files/" + fileId + "/processing-jobs")
                        .header(HttpHeaders.AUTHORIZATION, pmToken))
                .andExpect(status().isForbidden());

        // 미존재 파일은 404
        mockMvc.perform(post("/api/v1/profile-files/file-missing/processing-jobs")
                        .header(HttpHeaders.AUTHORIZATION, hrToken))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("PROFILE_FILE_NOT_FOUND"));

        // 실행 중(RUNNING) 재처리 요청 -> 409 CLIENT_JOB_CONFLICT
        mockMvc.perform(post("/api/v1/profile-files/" + fileId + "/processing-jobs")
                        .header(HttpHeaders.AUTHORIZATION, hrToken))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("CLIENT_JOB_CONFLICT"))
                .andExpect(jsonPath("$.fileId").value(fileId))
                .andExpect(jsonPath("$.activeJobId").isNotEmpty());

        // 1차 호출 해제 -> FAILED 확인
        releaseFirstCall.countDown();
        awaitFileStatus(hrToken, fileId, "FAILED");

        // 2차: 재시도 가능한 FAILED 파일에 API-022 재처리 요청 -> 202 Accepted (attempt=2) -> REVIEW_REQUIRED
        mockMvc.perform(post("/api/v1/profile-files/" + fileId + "/processing-jobs")
                        .header(HttpHeaders.AUTHORIZATION, hrToken))
                .andExpect(status().isAccepted())
                .andExpect(jsonPath("$.fileId").value(fileId))
                .andExpect(jsonPath("$.employeeId").value(empId))
                .andExpect(jsonPath("$.attempt").value(2))
                .andExpect(jsonPath("$.autoRetryCount").value(0))
                .andExpect(jsonPath("$.status").value("QUEUED"))
                .andExpect(jsonPath("$.fileStatus").value("QUEUED"))
                .andExpect(jsonPath("$.deadlineAt").isNotEmpty());

        String detailAfterRun2 = awaitFileStatus(hrToken, fileId, "REVIEW_REQUIRED");
        assertThat((Integer) JsonPath.read(detailAfterRun2, "$.summary.autoConfirmed")).isEqualTo(1);
        assertThat((Integer) JsonPath.read(detailAfterRun2, "$.summary.reviewRequired")).isEqualTo(1);

        // REVIEW_REQUIRED 파일에 API-022 요청 -> 409 CLIENT_JOB_CONFLICT (FAILED 상태만 재처리 허용)
        mockMvc.perform(post("/api/v1/profile-files/" + fileId + "/processing-jobs")
                        .header(HttpHeaders.AUTHORIZATION, hrToken))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("CLIENT_JOB_CONFLICT"))
                .andExpect(jsonPath("$.fileId").value(fileId))
                .andExpect(jsonPath("$.fileStatus").value("REVIEW_REQUIRED"));

        // COMPLETED 파일에 API-022 요청 -> 409 CLIENT_JOB_CONFLICT
        String completedFileId = uploadFor(hrToken, empId, "# 완료 파일 " + suffix);
        awaitFileStatus(hrToken, completedFileId, "COMPLETED");
        mockMvc.perform(post("/api/v1/profile-files/" + completedFileId + "/processing-jobs")
                        .header(HttpHeaders.AUTHORIZATION, hrToken))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("CLIENT_JOB_CONFLICT"))
                .andExpect(jsonPath("$.fileId").value(completedFileId))
                .andExpect(jsonPath("$.fileStatus").value("COMPLETED"));

        // 재시도 불가(failure_retryable=false) FAILED 파일에 API-022 요청 -> 400 REPROCESS_NOT_RETRYABLE
        String nonRetryableFileId = uploadFor(hrToken, empId, "# 파싱 불가 파일 " + suffix);
        awaitFileStatus(hrToken, nonRetryableFileId, "FAILED");
        Boolean retryable = jdbcTemplate.queryForObject(
                "SELECT failure_retryable FROM processing_job WHERE file_id = ? ORDER BY attempt DESC LIMIT 1",
                Boolean.class,
                nonRetryableFileId
        );
        assertThat(retryable).isFalse();

        mockMvc.perform(post("/api/v1/profile-files/" + nonRetryableFileId + "/processing-jobs")
                        .header(HttpHeaders.AUTHORIZATION, hrToken))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("REPROCESS_NOT_RETRYABLE"));

        // 동일 파일 재정규화 영속화 시 append-only 체인(previous_decision_id/is_latest) 및 review_cluster 카운트 감소 검증
        MvcResult run2Decisions = mockMvc.perform(get("/api/v1/profile-files/" + fileId + "/decisions")
                        .header(HttpHeaders.AUTHORIZATION, hrToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalElements").value(2))
                .andReturn();
        List<String> run2RoleDecisionIds = JsonPath.read(
                run2Decisions.getResponse().getContentAsString(),
                "$.items[?(@.entityType == 'ROLE')].decisionId"
        );
        assertThat(run2RoleDecisionIds).hasSize(1);
        String run2RoleDecisionId = run2RoleDecisionIds.get(0);

        Integer clusterCountBefore = jdbcTemplate.queryForObject(
                "SELECT mention_count FROM review_cluster WHERE entity_type = 'ROLE' AND cluster_key = ?",
                Integer.class,
                clusterKey
        );
        assertThat(clusterCountBefore).isEqualTo(1);

        String rerunJobId = "job-rerun-" + UUID.randomUUID().toString().replace("-", "");
        jdbcTemplate.update("""
                INSERT INTO processing_job (id, file_id, attempt, status, graph_sync_status, deadline_at)
                VALUES (?, ?, 3, 'SUCCEEDED', 'NOT_REQUESTED', NOW() + INTERVAL '15 minutes')
                """, rerunJobId, fileId);
        AiNormalizeResponse resolvedResponse = objectMapper.readValue(
                buildSingleRowResponse(fileId, empId, true, clusterKey),
                AiNormalizeResponse.class
        );
        transactionTemplate.executeWithoutResult(tx ->
                resultPersister.onNormalized(fileId, rerunJobId, empId, resolvedResponse)
        );

        // append-only 체인 검증: latestOnly=true는 2건, previousDecisionId == run2RoleDecisionId
        MvcResult latestDecisions = mockMvc.perform(get("/api/v1/profile-files/" + fileId + "/decisions")
                        .param("latestOnly", "true")
                        .header(HttpHeaders.AUTHORIZATION, hrToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalElements").value(2))
                .andReturn();
        List<String> prevIds = JsonPath.read(
                latestDecisions.getResponse().getContentAsString(),
                "$.items[?(@.entityType == 'ROLE')].previousDecisionId"
        );
        assertThat(prevIds).containsExactly(run2RoleDecisionId);

        // latestOnly=false는 2차(isLatest=false) + 3차(isLatest=true) 총 4건 이력 보존
        mockMvc.perform(get("/api/v1/profile-files/" + fileId + "/decisions")
                        .param("latestOnly", "false")
                        .header(HttpHeaders.AUTHORIZATION, hrToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalElements").value(4));

        // 재정규화로 REVIEW_REQUIRED가 해소되었으므로 review_cluster 카운트가 0으로 갱신됨
        Map<String, Object> clusterAfter = jdbcTemplate.queryForMap(
                "SELECT mention_count, employee_count FROM review_cluster WHERE entity_type = 'ROLE' AND cluster_key = ?",
                clusterKey
        );
        assertThat(clusterAfter.get("mention_count")).isEqualTo(0);
        assertThat(clusterAfter.get("employee_count")).isEqualTo(0);
    }

    @Test
    void MEMBER_SKILL과_SKILLSET은_카테고리_직무_문맥별로_별도_클러스터로_분리된다() throws Exception {
        String hrToken = bearerFor(Role.HR, null);
        String empA = uniqueEmpId("CTXA_");
        String empB = uniqueEmpId("CTXB_");
        jdbcTemplate.update("INSERT INTO employee (id, display_name) VALUES (?, ?)", empA, "문맥구성원A");
        jdbcTemplate.update("INSERT INTO employee (id, display_name) VALUES (?, ?)", empB, "문맥구성원B");

        String suffix = UUID.randomUUID().toString().replace("-", "").substring(0, 6);
        String skillRaw = "MySQL 8-" + suffix;
        String skillBaseKey = "mysql8" + suffix;
        String skillsetRaw = "Cloud Native-" + suffix;
        String skillsetBaseKey = "cloudnative" + suffix;

        HANDLER.set((callNum, reqBody) -> {
            JsonNode req = objectMapper.readTree(reqBody);
            String fileId = req.get("fileId").asString();
            String memberId = req.get("memberId").asString();
            return new FakeResponse(200, buildContextClusterResponse(
                    fileId,
                    memberId,
                    skillRaw,
                    skillBaseKey,
                    skillsetRaw,
                    skillsetBaseKey
            ));
        });

        String fileA = uploadFor(hrToken, empA, "# 문맥 테스트 A " + suffix);
        awaitFileStatus(hrToken, fileA, "REVIEW_REQUIRED");

        String fileB = uploadFor(hrToken, empB, "# 문맥 테스트 B " + suffix);
        awaitFileStatus(hrToken, fileB, "REVIEW_REQUIRED");

        // MEMBER_SKILL: 동일 raw("MySQL 8-<suffix>")라도 category가 다르면 별도 클러스터로 분리되고,
        // 같은 category의 empA/empB는 한 클러스터(mention_count=2, employee_count=2)로 묶인다.
        Map<String, Object> dbOpCluster = jdbcTemplate.queryForMap("""
                SELECT id, mention_count, employee_count
                FROM review_cluster
                WHERE entity_type = 'MEMBER_SKILL' AND cluster_key = ?
                """, skillBaseKey + "|db운영rdb");
        Map<String, Object> backendDbCluster = jdbcTemplate.queryForMap("""
                SELECT id, mention_count, employee_count
                FROM review_cluster
                WHERE entity_type = 'MEMBER_SKILL' AND cluster_key = ?
                """, skillBaseKey + "|백엔드개발데이터베이스");

        assertThat(dbOpCluster.get("id")).isNotEqualTo(backendDbCluster.get("id"));
        assertThat(dbOpCluster.get("mention_count")).isEqualTo(2);
        assertThat(dbOpCluster.get("employee_count")).isEqualTo(2);
        assertThat(backendDbCluster.get("mention_count")).isEqualTo(2);
        assertThat(backendDbCluster.get("employee_count")).isEqualTo(2);

        // sourceRow.cells("기술분류") 폴백 경로도 동일하게 문맥 키가 붙는지 검증
        Map<String, Object> fallbackCellCluster = jdbcTemplate.queryForMap("""
                SELECT mention_count, employee_count
                FROM review_cluster
                WHERE entity_type = 'MEMBER_SKILL' AND cluster_key = ?
                """, skillBaseKey + "|데이터엔지니어링");
        assertThat(fallbackCellCluster.get("mention_count")).isEqualTo(2);
        assertThat(fallbackCellCluster.get("employee_count")).isEqualTo(2);

        // SKILLSET: 동일 raw("Cloud Native-<suffix>")라도 job이 다르면 별도 클러스터로 분리
        Map<String, Object> infraJobCluster = jdbcTemplate.queryForMap("""
                SELECT id, mention_count, employee_count
                FROM review_cluster
                WHERE entity_type = 'SKILLSET' AND cluster_key = ?
                """, skillsetBaseKey + "|인프라아키텍처");
        Map<String, Object> appDevJobCluster = jdbcTemplate.queryForMap("""
                SELECT id, mention_count, employee_count
                FROM review_cluster
                WHERE entity_type = 'SKILLSET' AND cluster_key = ?
                """, skillsetBaseKey + "|애플리케이션개발");

        assertThat(infraJobCluster.get("id")).isNotEqualTo(appDevJobCluster.get("id"));
        assertThat(infraJobCluster.get("mention_count")).isEqualTo(2);
        assertThat(infraJobCluster.get("employee_count")).isEqualTo(2);
        assertThat(appDevJobCluster.get("mention_count")).isEqualTo(2);
        assertThat(appDevJobCluster.get("employee_count")).isEqualTo(2);
    }

    @Test
    void FAILED_파일과_동일한_해시의_신규_파일이_이미_성공했으면_재처리_시_409_CLIENT_DUPLICATE_FILE을_반환한다() throws Exception {
        String hrToken = bearerFor(Role.HR, null);
        String empId = uniqueEmpId("DUPRETRY_");
        jdbcTemplate.update("INSERT INTO employee (id, display_name) VALUES (?, ?)", empId, "중복재처리");

        String markdown = "# 동일해시 재처리 테스트 " + UUID.randomUUID();
        HANDLER.set((callNum, reqBody) -> {
            JsonNode req = objectMapper.readTree(reqBody);
            if (callNum == 1) {
                return new FakeResponse(500, "{\"detail\":\"first upload failed\"}");
            }
            return new FakeResponse(200, buildSingleRowResponse(
                    req.get("fileId").asString(),
                    req.get("memberId").asString(),
                    true,
                    "duprole"
            ));
        });

        String failedFileId = uploadFor(hrToken, empId, markdown);
        awaitFileStatus(hrToken, failedFileId, "FAILED");

        // 같은 내용으로 재업로드 -> 성공(COMPLETED)
        String succeededFileId = uploadFor(hrToken, empId, markdown);
        awaitFileStatus(hrToken, succeededFileId, "COMPLETED");

        // 이전 FAILED 파일을 API-022로 재처리 시도 -> uq_profile_file_employee_sha256 충돌 방어 409 CLIENT_DUPLICATE_FILE
        mockMvc.perform(post("/api/v1/profile-files/" + failedFileId + "/processing-jobs")
                        .header(HttpHeaders.AUTHORIZATION, hrToken))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("CLIENT_DUPLICATE_FILE"))
                .andExpect(jsonPath("$.existingFileId").value(succeededFileId));
    }

    @Test
    void 실계약_v069_응답처럼_preprocessed_sourceRows가_비어있어도_fallback_source_row를_생성해_131건_모두_저장하고_API_024_기본_전체_및_페이지네이션을_지원한다()
            throws Exception {
        String hrToken = bearerFor(Role.HR, null);
        String empId = uniqueEmpId("V069_");
        jdbcTemplate.update("INSERT INTO employee (id, display_name) VALUES (?, ?)", empId, "실계약검증");

        String v069Template = readFixture("fixtures/ai/normalize-response-v069.json");
        HANDLER.set((callNum, reqBody) -> {
            JsonNode req = objectMapper.readTree(reqBody);
            String patched = v069Template
                    .replace("\"fileId\": \"V069\"", "\"fileId\": \"" + req.get("fileId").asString() + "\"")
                    .replace("\"memberId\": \"V069\"", "\"memberId\": \"" + req.get("memberId").asString() + "\"");
            return new FakeResponse(200, patched);
        });

        String fileId = uploadFor(hrToken, empId, "# v069 실계약 검증 " + UUID.randomUUID());
        awaitFileStatus(hrToken, fileId, "REVIEW_REQUIRED");

        Integer rowCount = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM source_row WHERE file_id = ?",
                Integer.class,
                fileId
        );
        Integer decisionCount = jdbcTemplate.queryForObject(
                """
                SELECT COUNT(*)
                FROM decision_log dl
                JOIN source_row sr ON sr.id = dl.source_row_id
                WHERE sr.file_id = ? AND dl.is_latest = TRUE
                """,
                Integer.class,
                fileId
        );
        assertThat(rowCount).isGreaterThan(0);
        assertThat(decisionCount).isEqualTo(131);

        // API-024: page/size 생략 시 잘림 없이 131건 전체 반환
        mockMvc.perform(get("/api/v1/profile-files/" + fileId + "/decisions")
                        .header(HttpHeaders.AUTHORIZATION, hrToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items.length()").value(131))
                .andExpect(jsonPath("$.totalElements").value(131))
                .andExpect(jsonPath("$.page").value(0))
                .andExpect(jsonPath("$.size").value(131));

        // API-024: page/size 명시 시 페이지네이션 적용
        mockMvc.perform(get("/api/v1/profile-files/" + fileId + "/decisions")
                        .param("page", "0")
                        .param("size", "10")
                        .header(HttpHeaders.AUTHORIZATION, hrToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items.length()").value(10))
                .andExpect(jsonPath("$.totalElements").value(131))
                .andExpect(jsonPath("$.page").value(0))
                .andExpect(jsonPath("$.size").value(10));

        // API-024: page만 지정 시 기본 size=50 적용
        mockMvc.perform(get("/api/v1/profile-files/" + fileId + "/decisions")
                        .param("page", "1")
                        .header(HttpHeaders.AUTHORIZATION, hrToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items.length()").value(50))
                .andExpect(jsonPath("$.totalElements").value(131))
                .andExpect(jsonPath("$.page").value(1))
                .andExpect(jsonPath("$.size").value(50));
    }

    @Test
    void 결과_저장_중_예외가_발생하면_작업_성공_전이까지_함께_롤백되고_RESULT_SAVE_FAILED로_기록된다() {
        String empId = uniqueEmpId("ROLLBACK_");
        String fileId = "file-rb-" + UUID.randomUUID().toString().replace("-", "");
        String jobId = "job-rb-" + UUID.randomUUID().toString().replace("-", "");
        String sha256 = UUID.randomUUID().toString().replace("-", "") + UUID.randomUUID().toString().replace("-", "");

        User uploader = userRepository.insert(
                "rb-hr-" + UUID.randomUUID().toString().substring(0, 8) + "@sk.com",
                "hash",
                "RB HR",
                Role.HR,
                null
        );
        jdbcTemplate.update("INSERT INTO employee (id, display_name) VALUES (?, ?)", empId, "롤백테스트");
        String storagePath = profileFileStorage.save(empId, fileId, "# rollback test".getBytes(StandardCharsets.UTF_8));
        jdbcTemplate.update("""
                INSERT INTO profile_file (id, employee_id, input_kind, file_name, storage_path, sha256, version, status, is_active, uploaded_by)
                VALUES (?, ?, 'MARKDOWN', 'rb.md', ?, ?, 1, 'QUEUED', FALSE, ?)
                """, fileId, empId, storagePath, sha256, uploader.id());
        jdbcTemplate.update("""
                INSERT INTO processing_job (id, file_id, attempt, status, graph_sync_status, deadline_at)
                VALUES (?, ?, 1, 'QUEUED', 'NOT_REQUESTED', NOW() + INTERVAL '15 minutes')
                """, jobId, fileId);

        HANDLER.set((callNum, reqBody) -> new FakeResponse(200, buildSingleRowResponse(fileId, empId, true, "rbrole")));

        ProfileNormalizationResultHandler failingHandler = (fId, jId, eId, response) -> {
            throw new IllegalStateException("simulated persistence failure");
        };
        StaticListableBeanFactory beanFactory = new StaticListableBeanFactory();
        beanFactory.addBean("failingHandler", failingHandler);
        ObjectProvider<ProfileNormalizationResultHandler> provider =
                beanFactory.getBeanProvider(ProfileNormalizationResultHandler.class);

        ProfileNormalizationService isolatedService = new ProfileNormalizationService(
                profileFileRepository,
                profileFileStorage,
                aiNormalizeClient,
                aiNormalizeProperties,
                transactionTemplate,
                provider
        );
        try {
            isolatedService.executeNormalization(fileId, jobId);
        } finally {
            isolatedService.shutdown();
        }

        // markJobSucceeded가 롤백되고 FAILED / RESULT_SAVE_FAILED로 마감되어야 한다
        Map<String, Object> fileRow = jdbcTemplate.queryForMap(
                "SELECT status, is_active FROM profile_file WHERE id = ?",
                fileId
        );
        assertThat(fileRow.get("status")).isEqualTo("FAILED");
        assertThat(fileRow.get("is_active")).isEqualTo(false);

        Map<String, Object> jobRow = jdbcTemplate.queryForMap(
                "SELECT status, failure_stage, failure_code, failure_retryable FROM processing_job WHERE id = ?",
                jobId
        );
        assertThat(jobRow.get("status")).isEqualTo("FAILED");
        assertThat(jobRow.get("failure_stage")).isEqualTo("SAVE");
        assertThat(jobRow.get("failure_code")).isEqualTo("RESULT_SAVE_FAILED");
        assertThat(jobRow.get("failure_retryable")).isEqualTo(true);
    }

    private String bearerFor(Role role, String employeeId) {
        String email = role.name().toLowerCase() + "-p64-" + UUID.randomUUID().toString().substring(0, 8) + "@sk.com";
        User saved = userRepository.insert(email, "hash", role.name(), role, employeeId);
        return "Bearer " + accessTokenIssuer.issue(saved);
    }

    private String uploadFor(String bearer, String employeeId, String content) throws Exception {
        MockMultipartFile file = new MockMultipartFile(
                "file",
                "profile.md",
                "text/markdown",
                content.getBytes(StandardCharsets.UTF_8)
        );
        MvcResult result = mockMvc.perform(multipart("/api/v1/profile-files")
                        .file(file)
                        .param("employeeId", employeeId)
                        .header(HttpHeaders.AUTHORIZATION, bearer))
                .andExpect(status().isAccepted())
                .andReturn();
        return JsonPath.read(result.getResponse().getContentAsString(), "$.fileId");
    }

    private String awaitFileStatus(String bearer, String fileId, String expectedStatus) throws Exception {
        long deadline = System.nanoTime() + Duration.ofSeconds(10).toNanos();
        String lastBody = null;
        while (System.nanoTime() < deadline) {
            MvcResult result = mockMvc.perform(get("/api/v1/profile-files/" + fileId)
                            .header(HttpHeaders.AUTHORIZATION, bearer))
                    .andExpect(status().isOk())
                    .andReturn();
            lastBody = result.getResponse().getContentAsString();
            String status = JsonPath.read(lastBody, "$.status");
            if (expectedStatus.equals(status)) {
                return lastBody;
            }
            if ("FAILED".equals(status) && !"FAILED".equals(expectedStatus)) {
                throw new AssertionError("Expected status " + expectedStatus + " but got FAILED: " + lastBody);
            }
            Thread.sleep(30);
        }
        throw new AssertionError("Timed out waiting for status " + expectedStatus + ", lastBody=" + lastBody);
    }

    private static String uniqueEmpId(String prefix) {
        return prefix + UUID.randomUUID().toString().replace("-", "").substring(0, 8).toUpperCase();
    }

    private static String readFixture(String classpathLocation) throws IOException {
        try (InputStream is = new ClassPathResource(classpathLocation).getInputStream()) {
            return new String(is.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    private static String buildRichReviewResponse(
            String fileId,
            String memberId,
            String rawRole,
            String roleClusterKey,
            String suffix
    ) {
        return """
                {
                  "fileId": "%1$s",
                  "memberId": "%2$s",
                  "standardVersion": "2026-04-20T00:00:00Z",
                  "preprocessed": {
                    "fileId": "%1$s",
                    "memberId": "%2$s",
                    "sourceRows": [
                      {
                        "rowId": "%1$s:10",
                        "line": 10,
                        "section": "project",
                        "subsection": "SI",
                        "cells": {
                          "프로젝트명": "신규 클라우드 전환",
                          "역할": "%3$s",
                          "기술": "Java"
                        }
                      },
                      {
                        "rowId": "%1$s:20",
                        "line": 20,
                        "section": "assignment",
                        "cells": {
                          "소속팀": "미등록클라우드팀-%5$s"
                        }
                      },
                      {
                        "rowId": "%1$s:30",
                        "line": 30,
                        "section": "certification",
                        "cells": {
                          "자격증": "정보처리기사, CustomCert-%5$s"
                        }
                      }
                    ],
                    "mentions": [
                      {
                        "mentionId": "%1$s:10:role:0",
                        "type": "ROLE",
                        "rowId": "%1$s:10",
                        "sourceField": "role",
                        "fragmentIndex": 0,
                        "raw": "%3$s",
                        "key": "%4$s",
                        "evidenceSentence": "역할: %3$s"
                      },
                      {
                        "mentionId": "%1$s:30:cert_name:1",
                        "type": "CERT_NAME",
                        "rowId": "%1$s:30",
                        "sourceField": "cert_name",
                        "fragmentIndex": 1,
                        "raw": "CustomCert-%5$s",
                        "key": "customcert%5$s"
                      }
                    ]
                  },
                  "normalized": {
                    "summary": { "AUTO": 2, "HR": 4 },
                    "mentions": [
                      {
                        "mentionId": "%1$s:10:skills:0",
                        "rowId": "%1$s:10",
                        "type": "SKILL",
                        "sourceField": "skills",
                        "fragmentIndex": 0,
                        "raw": "Java",
                        "status": "AUTO",
                        "standardId": "S001",
                        "standardName": "Java",
                        "hrReason": null,
                        "suggestions": [],
                        "confidence": 1.0,
                        "by": "rule",
                        "modelVersion": null,
                        "reason": "규칙: 키 일치"
                      },
                      {
                        "mentionId": "%1$s:10:role:0",
                        "rowId": "%1$s:10",
                        "type": "ROLE",
                        "sourceField": "role",
                        "fragmentIndex": 0,
                        "raw": "%3$s",
                        "status": "HR",
                        "standardId": null,
                        "standardName": null,
                        "hrReason": "LOW_CONFIDENCE",
                        "suggestions": [
                          { "standardId": "R05", "name": "SA", "probability": 0.72 },
                          { "standardId": "R17", "name": "인프라 엔지니어", "probability": 0.18 }
                        ],
                        "confidence": 0.72,
                        "by": "jev",
                        "modelVersion": "test-1.0.0",
                        "reason": "자동 기준값 미만"
                      },
                      {
                        "mentionId": "%1$s:10:project:0",
                        "rowId": "%1$s:10",
                        "type": "PROJECT",
                        "sourceField": "project_name",
                        "fragmentIndex": 0,
                        "raw": "신규 클라우드 전환-%5$s",
                        "status": "HR",
                        "standardId": null,
                        "standardName": null,
                        "hrReason": "NEW",
                        "suggestions": [],
                        "confidence": 0.0,
                        "by": "jev",
                        "modelVersion": "test-1.0.0",
                        "reason": "신규 프로젝트"
                      },
                      {
                        "mentionId": "%1$s:20:team:0",
                        "rowId": "%1$s:20",
                        "type": "TEAM",
                        "sourceField": "team_name",
                        "fragmentIndex": 0,
                        "raw": "미등록클라우드팀-%5$s",
                        "status": "HR",
                        "standardId": null,
                        "standardName": null,
                        "hrReason": "NEW",
                        "suggestions": [],
                        "confidence": 0.0,
                        "by": "jev",
                        "modelVersion": "test-1.0.0",
                        "reason": "신규 팀"
                      },
                      {
                        "mentionId": "%1$s:30:cert_name:0",
                        "rowId": "%1$s:30",
                        "type": "CERT_NAME",
                        "sourceField": "cert_name",
                        "fragmentIndex": 0,
                        "raw": "정보처리기사",
                        "status": "AUTO",
                        "standardId": "CE001",
                        "standardName": "정보처리기사",
                        "hrReason": null,
                        "suggestions": [],
                        "confidence": 1.0,
                        "by": "alias",
                        "modelVersion": null,
                        "reason": "별칭 일치"
                      },
                      {
                        "mentionId": "%1$s:30:cert_name:1",
                        "rowId": "%1$s:30",
                        "type": "CERT_NAME",
                        "sourceField": "cert_name",
                        "fragmentIndex": 1,
                        "raw": "CustomCert-%5$s",
                        "status": "HR",
                        "standardId": null,
                        "standardName": null,
                        "hrReason": "NEW",
                        "suggestions": [],
                        "confidence": 0.45,
                        "by": "jev-retry",
                        "modelVersion": "test-1.0.0",
                        "reason": "미등록 자격증"
                      }
                    ]
                  }
                }
                """.formatted(fileId, memberId, rawRole, roleClusterKey, suffix);
    }

    private static String buildSingleRowResponse(
            String fileId,
            String memberId,
            boolean resolvedRole,
            String roleClusterKey
    ) {
        String roleMention = resolvedRole
                ? """
                  {
                    "mentionId": "%1$s:1:role:0",
                    "rowId": "%1$s:1",
                    "type": "ROLE",
                    "sourceField": "role",
                    "fragmentIndex": 0,
                    "raw": "InfraSA",
                    "status": "AUTO",
                    "standardId": "R05",
                    "standardName": "SA",
                    "hrReason": null,
                    "suggestions": [],
                    "confidence": 1.0,
                    "by": "alias",
                    "modelVersion": null,
                    "reason": "별칭 일치"
                  }
                  """.formatted(fileId)
                : """
                  {
                    "mentionId": "%1$s:1:role:0",
                    "rowId": "%1$s:1",
                    "type": "ROLE",
                    "sourceField": "role",
                    "fragmentIndex": 0,
                    "raw": "InfraSA",
                    "status": "HR",
                    "standardId": null,
                    "standardName": null,
                    "hrReason": "LOW_CONFIDENCE",
                    "suggestions": [{ "standardId": "R05", "name": "SA", "probability": 0.72 }],
                    "confidence": 0.72,
                    "by": "jev",
                    "modelVersion": "test-1.0.0",
                    "reason": "자동 기준값 미만"
                  }
                  """.formatted(fileId);
        String summaryJson = resolvedRole ? "{ \"AUTO\": 2, \"HR\": 0 }" : "{ \"AUTO\": 1, \"HR\": 1 }";
        return """
                {
                  "fileId": "%1$s",
                  "memberId": "%2$s",
                  "standardVersion": "2026-04-20T00:00:00Z",
                  "preprocessed": {
                    "fileId": "%1$s",
                    "memberId": "%2$s",
                    "sourceRows": [
                      {
                        "rowId": "%1$s:1",
                        "line": 1,
                        "section": "project",
                        "cells": { "역할": "InfraSA", "기술": "Java" }
                      }
                    ],
                    "mentions": [
                      {
                        "mentionId": "%1$s:1:role:0",
                        "type": "ROLE",
                        "rowId": "%1$s:1",
                        "sourceField": "role",
                        "fragmentIndex": 0,
                        "raw": "InfraSA",
                        "key": "%3$s"
                      }
                    ]
                  },
                  "normalized": {
                    "summary": %4$s,
                    "mentions": [
                      {
                        "mentionId": "%1$s:1:skills:0",
                        "rowId": "%1$s:1",
                        "type": "SKILL",
                        "sourceField": "skills",
                        "fragmentIndex": 0,
                        "raw": "Java",
                        "status": "AUTO",
                        "standardId": "S001",
                        "standardName": "Java",
                        "hrReason": null,
                        "suggestions": [],
                        "confidence": 1.0,
                        "by": "rule",
                        "modelVersion": null,
                        "reason": "규칙: 키 일치"
                      },
                      %5$s
                    ]
                  }
                }
                """.formatted(fileId, memberId, roleClusterKey, summaryJson, roleMention);
    }

    private static String buildContextClusterResponse(
            String fileId,
            String memberId,
            String skillRaw,
            String skillBaseKey,
            String skillsetRaw,
            String skillsetBaseKey
    ) {
        return """
                {
                  "fileId": "%1$s",
                  "memberId": "%2$s",
                  "standardVersion": "2026-04-20T00:00:00Z",
                  "preprocessed": {
                    "fileId": "%1$s",
                    "memberId": "%2$s",
                    "sourceRows": [
                      {
                        "rowId": "%1$s:10",
                        "line": 10,
                        "section": "member_skill",
                        "cells": { "기술분류": "DB운영_RDB", "보유스킬": "%3$s" }
                      },
                      {
                        "rowId": "%1$s:11",
                        "line": 11,
                        "section": "member_skill",
                        "cells": { "기술분류": "백엔드 개발_데이터베이스", "보유스킬": "%3$s" }
                      },
                      {
                        "rowId": "%1$s:12",
                        "line": 12,
                        "section": "member_skill",
                        "cells": { "기술분류": "데이터 엔지니어링", "보유스킬": "%3$s" }
                      },
                      {
                        "rowId": "%1$s:20",
                        "line": 20,
                        "section": "job",
                        "cells": { "직무": "인프라 아키텍처", "스킬셋": "%5$s" }
                      },
                      {
                        "rowId": "%1$s:21",
                        "line": 21,
                        "section": "job",
                        "cells": { "직무": "애플리케이션 개발", "스킬셋": "%5$s" }
                      }
                    ],
                    "mentions": [
                      {
                        "mentionId": "%1$s:10:member_skill:0",
                        "type": "MEMBER_SKILL",
                        "rowId": "%1$s:10",
                        "sourceField": "member_skill",
                        "fragmentIndex": 0,
                        "raw": "%3$s",
                        "key": "%4$s",
                        "context": { "category": "DB운영_RDB" }
                      },
                      {
                        "mentionId": "%1$s:11:member_skill:0",
                        "type": "MEMBER_SKILL",
                        "rowId": "%1$s:11",
                        "sourceField": "member_skill",
                        "fragmentIndex": 0,
                        "raw": "%3$s",
                        "key": "%4$s",
                        "context": { "category": "백엔드 개발_데이터베이스" }
                      },
                      {
                        "mentionId": "%1$s:20:skillset:0",
                        "type": "SKILLSET",
                        "rowId": "%1$s:20",
                        "sourceField": "skillset",
                        "fragmentIndex": 0,
                        "raw": "%5$s",
                        "key": "%6$s",
                        "context": { "job": "인프라 아키텍처" }
                      },
                      {
                        "mentionId": "%1$s:21:skillset:0",
                        "type": "SKILLSET",
                        "rowId": "%1$s:21",
                        "sourceField": "skillset",
                        "fragmentIndex": 0,
                        "raw": "%5$s",
                        "key": "%6$s",
                        "context": { "job": "애플리케이션 개발" }
                      }
                    ]
                  },
                  "normalized": {
                    "summary": { "AUTO": 0, "HR": 5 },
                    "mentions": [
                      {
                        "mentionId": "%1$s:10:member_skill:0",
                        "rowId": "%1$s:10",
                        "type": "MEMBER_SKILL",
                        "sourceField": "member_skill",
                        "fragmentIndex": 0,
                        "raw": "%3$s",
                        "status": "HR",
                        "standardId": null,
                        "standardName": null,
                        "hrReason": "LOW_CONFIDENCE",
                        "suggestions": [{ "standardId": "MS030", "name": "MySQL", "probability": 0.70 }],
                        "confidence": 0.70,
                        "by": "jev",
                        "modelVersion": "test-1.0.0",
                        "reason": "자동 기준값 미만"
                      },
                      {
                        "mentionId": "%1$s:11:member_skill:0",
                        "rowId": "%1$s:11",
                        "type": "MEMBER_SKILL",
                        "sourceField": "member_skill",
                        "fragmentIndex": 0,
                        "raw": "%3$s",
                        "status": "HR",
                        "standardId": null,
                        "standardName": null,
                        "hrReason": "LOW_CONFIDENCE",
                        "suggestions": [{ "standardId": "MS118", "name": "MySQL", "probability": 0.70 }],
                        "confidence": 0.70,
                        "by": "jev",
                        "modelVersion": "test-1.0.0",
                        "reason": "자동 기준값 미만"
                      },
                      {
                        "mentionId": "%1$s:12:member_skill:0",
                        "rowId": "%1$s:12",
                        "type": "MEMBER_SKILL",
                        "sourceField": "member_skill",
                        "fragmentIndex": 0,
                        "raw": "%3$s",
                        "status": "HR",
                        "standardId": null,
                        "standardName": null,
                        "hrReason": "NEW",
                        "suggestions": [],
                        "confidence": 0.40,
                        "by": "jev",
                        "modelVersion": "test-1.0.0",
                        "reason": "신규 보유기술"
                      },
                      {
                        "mentionId": "%1$s:20:skillset:0",
                        "rowId": "%1$s:20",
                        "type": "SKILLSET",
                        "sourceField": "skillset",
                        "fragmentIndex": 0,
                        "raw": "%5$s",
                        "status": "HR",
                        "standardId": null,
                        "standardName": null,
                        "hrReason": "NEW",
                        "suggestions": [],
                        "confidence": 0.50,
                        "by": "jev",
                        "modelVersion": "test-1.0.0",
                        "reason": "신규 스킬셋"
                      },
                      {
                        "mentionId": "%1$s:21:skillset:0",
                        "rowId": "%1$s:21",
                        "type": "SKILLSET",
                        "sourceField": "skillset",
                        "fragmentIndex": 0,
                        "raw": "%5$s",
                        "status": "HR",
                        "standardId": null,
                        "standardName": null,
                        "hrReason": "NEW",
                        "suggestions": [],
                        "confidence": 0.50,
                        "by": "jev",
                        "modelVersion": "test-1.0.0",
                        "reason": "신규 스킬셋"
                      }
                    ]
                  }
                }
                """.formatted(fileId, memberId, skillRaw, skillBaseKey, skillsetRaw, skillsetBaseKey);
    }
}
