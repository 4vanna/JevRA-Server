package com.jevra.server.profile;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import com.jevra.server.TestcontainersConfiguration;
import com.jevra.server.ai.AiNormalizeClient;
import com.jevra.server.ai.AiNormalizeException;
import com.jevra.server.ai.HttpAiNormalizeClient;
import com.jevra.server.ai.dto.AiNormalizeRequest;
import com.jevra.server.auth.AccessTokenIssuer;
import com.jevra.server.user.Role;
import com.jevra.server.user.User;
import com.jevra.server.user.UserRepository;
import com.sun.net.httpserver.HttpServer;
import jakarta.validation.Validator;
import java.io.IOException;
import java.io.InputStream;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BiFunction;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.core.io.ClassPathResource;
import org.springframework.http.HttpHeaders;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import tools.jackson.databind.ObjectMapper;

@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
class ProfileNormalizationRealIntegrationTests {

    private record FakeResponse(int status, String body, long delayMillis) {
    }

    private static final HttpServer FAKE_AI;
    private static final CopyOnWriteArrayList<String> RECEIVED_PATHS = new CopyOnWriteArrayList<>();
    private static final CopyOnWriteArrayList<String> RECEIVED_UPGRADES = new CopyOnWriteArrayList<>();
    private static final CopyOnWriteArrayList<String> RECEIVED_BODIES = new CopyOnWriteArrayList<>();
    private static final AtomicReference<BiFunction<Integer, String, FakeResponse>> HANDLER =
            new AtomicReference<>((callNum, reqBody) -> new FakeResponse(200, "{}", 0));

    static {
        try {
            FAKE_AI = HttpServer.create(new InetSocketAddress("localhost", 0), 0);
            FAKE_AI.createContext("/", exchange -> {
                String requestBody = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
                RECEIVED_PATHS.add(exchange.getRequestMethod() + " " + exchange.getRequestURI().getPath());
                RECEIVED_BODIES.add(requestBody);
                int callNum = RECEIVED_BODIES.size();
                String upgrade = exchange.getRequestHeaders().getFirst("Upgrade");
                if (upgrade != null) {
                    RECEIVED_UPGRADES.add(upgrade);
                }

                FakeResponse response = HANDLER.get().apply(callNum, requestBody);
                if (response.delayMillis() > 0) {
                    try {
                        Thread.sleep(response.delayMillis());
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                    }
                }
                byte[] bytes = response.body().getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().set("Content-Type", "application/json");
                try {
                    exchange.sendResponseHeaders(response.status(), bytes.length);
                    try (var out = exchange.getResponseBody()) {
                        out.write(bytes);
                    }
                } catch (IOException ignored) {
                    // 타임아웃 테스트에서 클라이언트가 연결을 먼저 닫은 경우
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
        registry.add("jevra.ai.normalize.read-timeout", () -> "400ms");
        registry.add("jevra.ai.normalize.max-auto-retries", () -> "1");
        registry.add("jevra.ai.normalize.retry-backoff", () -> "10ms");
    }

    @AfterAll
    static void stopServer() {
        FAKE_AI.stop(0);
    }

    @BeforeEach
    void resetServer() {
        RECEIVED_PATHS.clear();
        RECEIVED_UPGRADES.clear();
        RECEIVED_BODIES.clear();
        HANDLER.set((callNum, reqBody) -> new FakeResponse(200, "{}", 0));
    }

    @Autowired
    MockMvc mockMvc;

    @Autowired
    AccessTokenIssuer accessTokenIssuer;

    @Autowired
    UserRepository userRepository;

    @Autowired
    AiNormalizeClient aiNormalizeClient;

    @Autowired
    ObjectMapper objectMapper;

    @Autowired
    Validator validator;

    @Autowired
    JdbcTemplate jdbcTemplate;

    private String bearerFor(Role role, String employeeId) {
        String suffix = UUID.randomUUID().toString().substring(0, 8);
        User user = userRepository.insert(
                role.name().toLowerCase() + "-real-" + suffix + "@sk.com",
                "bcrypt-hash",
                role.name() + "-" + suffix,
                role,
                employeeId
        );
        return "Bearer " + accessTokenIssuer.issue(user);
    }

    private static String uniqueEmpId(String prefix) {
        return prefix + UUID.randomUUID().toString().substring(0, 8);
    }

    @Test
    void Real_모드에서_원본_MD를_HTTP_1_1로_전달하고_HR검토_및_자동완료_상태를_반영한다() throws Exception {
        assertThat(aiNormalizeClient).isInstanceOf(HttpAiNormalizeClient.class);

        String empId = uniqueEmpId("REAL_");
        String hrToken = bearerFor(Role.HR, empId);

        // 1) HR 검토 필요 응답 -> REVIEW_REQUIRED
        String v072Fixture = readClasspath("fixtures/ai/normalize-response-v072.json");
        HANDLER.set((callNum, reqBody) -> {
            String reqFileId = JsonPath.read(reqBody, "$.fileId");
            return new FakeResponse(200, v072Fixture.replace("file-v072-001", reqFileId), 0);
        });

        String rawMarkdown = "# 구성원 " + empId + "\n\n| 프로젝트 | 고객사 |\n| --- | --- |\n| 철도 | 철도공 |\n";
        String fileId1 = uploadAndGetFileId(hrToken, empId, "v072.md", rawMarkdown);

        awaitTerminalStatus(fileId1, "REVIEW_REQUIRED");

        assertThat(RECEIVED_PATHS).containsExactly("POST /api/v1/normalize");
        assertThat(RECEIVED_UPGRADES).isEmpty();
        AiNormalizeRequest sentReq = objectMapper.readValue(RECEIVED_BODIES.get(0), AiNormalizeRequest.class);
        assertThat(sentReq.fileId()).isEqualTo(fileId1);
        assertThat(sentReq.memberId()).isEqualTo(empId);
        assertThat(sentReq.markdown()).isEqualTo(rawMarkdown);

        Map<String, Object> job1 = jdbcTemplate.queryForMap(
                "SELECT status, auto_retry_count, catalog_version, model_version, result_payload_sha256 FROM processing_job WHERE file_id = ?",
                fileId1
        );
        assertThat(job1.get("status")).isEqualTo("SUCCEEDED");
        assertThat(job1.get("auto_retry_count")).isEqualTo(0);
        assertThat(job1.get("catalog_version")).isEqualTo("2026-11-26.1");
        assertThat(job1.get("model_version")).isEqualTo("jev-1.13.0");
        assertThat((String) job1.get("result_payload_sha256")).hasSize(64);

        // 2) HR 0건(AUTO만) + standardVersion 빈 값 -> COMPLETED, is_active=true, catalog_version=null
        RECEIVED_PATHS.clear();
        RECEIVED_BODIES.clear();
        HANDLER.set((callNum, reqBody) -> {
            String reqFileId = JsonPath.read(reqBody, "$.fileId");
            return new FakeResponse(200, autoOnlyResponseJson(reqFileId, empId), 0);
        });

        String fileId2 = uploadAndGetFileId(hrToken, empId, "auto.md", "# 자동완료 " + empId);
        awaitTerminalStatus(fileId2, "COMPLETED");

        mockMvc.perform(get("/api/v1/profile-files/" + fileId2)
                        .header(HttpHeaders.AUTHORIZATION, hrToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("COMPLETED"))
                .andExpect(jsonPath("$.isActive").value(true))
                .andExpect(jsonPath("$.autoRetryCount").value(0))
                .andExpect(jsonPath("$.failure").doesNotExist());

        String catalogVersion2 = jdbcTemplate.queryForObject(
                "SELECT catalog_version FROM processing_job WHERE file_id = ?", String.class, fileId2);
        assertThat(catalogVersion2).isNull();
    }

    @Test
    void AI_응답의_fileId가_요청과_다르면_재시도없이_INVALID_AI_RESPONSE로_FAILED가_된다() throws Exception {
        String empId = uniqueEmpId("MIS_");
        String hrToken = bearerFor(Role.HR, empId);

        HANDLER.set((callNum, reqBody) -> new FakeResponse(200, autoOnlyResponseJson("file-wrong-id", empId), 0));

        String fileId = uploadAndGetFileId(hrToken, empId, "mismatch.md", "# fileId 불일치 " + empId);
        awaitTerminalStatus(fileId, "FAILED");

        assertThat(RECEIVED_PATHS).hasSize(1);
        mockMvc.perform(get("/api/v1/profile-files/" + fileId)
                        .header(HttpHeaders.AUTHORIZATION, hrToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("FAILED"))
                .andExpect(jsonPath("$.autoRetryCount").value(0))
                .andExpect(jsonPath("$.failure.stage").value("OUTPUT"))
                .andExpect(jsonPath("$.failure.code").value("INVALID_AI_RESPONSE"))
                .andExpect(jsonPath("$.failure.retryable").value(false));
    }

    @Test
    void AI_400_및_422_오류는_자동_재시도_없이_즉시_FAILED와_실패단계를_기록한다() throws Exception {
        String empId = uniqueEmpId("ERR4_");
        String hrToken = bearerFor(Role.HR, empId);

        // 1) 400 INVALID_INPUT -> auto_retry_count=0, retryable=false, stage=null
        String invalidInputJson = readClasspath("fixtures/ai/normalize-error-invalid-input.json");
        HANDLER.set((callNum, reqBody) -> new FakeResponse(400, invalidInputJson, 0));

        String file400 = uploadAndGetFileId(hrToken, empId, "bad_input.md", "# 400 테스트 " + empId);
        awaitTerminalStatus(file400, "FAILED");

        assertThat(RECEIVED_PATHS).hasSize(1);
        mockMvc.perform(get("/api/v1/profile-files/" + file400)
                        .header(HttpHeaders.AUTHORIZATION, hrToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("FAILED"))
                .andExpect(jsonPath("$.autoRetryCount").value(0))
                .andExpect(jsonPath("$.failure.stage").doesNotExist())
                .andExpect(jsonPath("$.failure.code").value("INVALID_INPUT"))
                .andExpect(jsonPath("$.failure.message").value("fileId 없음"))
                .andExpect(jsonPath("$.failure.retryable").value(false));

        // 2) 422 PARSE_FAILED -> auto_retry_count=0, retryable=false, stage=PARSE
        RECEIVED_PATHS.clear();
        String parseErrorJson = readClasspath("fixtures/ai/normalize-error-parse.json");
        HANDLER.set((callNum, reqBody) -> new FakeResponse(422, parseErrorJson, 0));

        String file422 = uploadAndGetFileId(hrToken, empId, "bad_table.md", "# 422 파싱 실패 " + empId);
        awaitTerminalStatus(file422, "FAILED");

        assertThat(RECEIVED_PATHS).hasSize(1);
        mockMvc.perform(get("/api/v1/profile-files/" + file422)
                        .header(HttpHeaders.AUTHORIZATION, hrToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("FAILED"))
                .andExpect(jsonPath("$.autoRetryCount").value(0))
                .andExpect(jsonPath("$.failure.stage").value("PARSE"))
                .andExpect(jsonPath("$.failure.code").value("PARSE_FAILED"))
                .andExpect(jsonPath("$.failure.retryable").value(false));
    }

    @Test
    void AI_500_오류는_같은_잡에서_1회_자동_재시도후_성공하거나_최종_FAILED로_마감한다() throws Exception {
        String empId = uniqueEmpId("ERR5_");
        String hrToken = bearerFor(Role.HR, empId);
        String stageErrorJson = readClasspath("fixtures/ai/normalize-error-stage.json");

        // 1) 1차 500 -> 2차 200 성공: auto_retry_count=1, COMPLETED
        HANDLER.set((callNum, reqBody) -> {
            if (callNum == 1) {
                return new FakeResponse(500, stageErrorJson, 0);
            }
            String reqFileId = JsonPath.read(reqBody, "$.fileId");
            return new FakeResponse(200, autoOnlyResponseJson(reqFileId, empId), 0);
        });

        String fileRecovered = uploadAndGetFileId(hrToken, empId, "retry_ok.md", "# 500 후 성공 " + empId);
        awaitTerminalStatus(fileRecovered, "COMPLETED");

        assertThat(RECEIVED_PATHS).hasSize(2);
        mockMvc.perform(get("/api/v1/profile-files/" + fileRecovered)
                        .header(HttpHeaders.AUTHORIZATION, hrToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("COMPLETED"))
                .andExpect(jsonPath("$.autoRetryCount").value(1))
                .andExpect(jsonPath("$.failure").doesNotExist());

        // 2) 1차·2차 모두 500 -> auto_retry_count=1, FAILED (stage=JUDGE, retryable=true)
        RECEIVED_PATHS.clear();
        RECEIVED_BODIES.clear();
        HANDLER.set((callNum, reqBody) -> new FakeResponse(500, stageErrorJson, 0));

        String fileFailed = uploadAndGetFileId(hrToken, empId, "retry_fail.md", "# 500 연속 실패 " + empId);
        awaitTerminalStatus(fileFailed, "FAILED");

        assertThat(RECEIVED_PATHS).hasSize(2);
        mockMvc.perform(get("/api/v1/profile-files/" + fileFailed)
                        .header(HttpHeaders.AUTHORIZATION, hrToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("FAILED"))
                .andExpect(jsonPath("$.autoRetryCount").value(1))
                .andExpect(jsonPath("$.failure.stage").value("JUDGE"))
                .andExpect(jsonPath("$.failure.code").value("STAGE_FAILED"))
                .andExpect(jsonPath("$.failure.retryable").value(true));
    }

    @Test
    void AI_응답_타임아웃시_업로드_응답은_즉시_202이고_자동_재시도없이_AI_TIMEOUT으로_FAILED가_된다() throws Exception {
        String empId = uniqueEmpId("TMO_");
        String hrToken = bearerFor(Role.HR, empId);

        // read-timeout(400ms)보다 길게 지연(1000ms)
        HANDLER.set((callNum, reqBody) -> {
            String reqFileId = JsonPath.read(reqBody, "$.fileId");
            return new FakeResponse(200, autoOnlyResponseJson(reqFileId, empId), 1_000);
        });

        long started = System.nanoTime();
        String fileId = uploadAndGetFileId(hrToken, empId, "slow.md", "# 타임아웃 테스트 " + empId);
        long uploadElapsedMs = Duration.ofNanos(System.nanoTime() - started).toMillis();

        // 업로드 API는 AI 호출을 기다리지 않고 즉시 202 반환
        assertThat(uploadElapsedMs).isLessThan(1_000);

        awaitTerminalStatus(fileId, "FAILED");
        // 중복 LLM 호출 방지를 위해 타임아웃은 자동 재시도하지 않고 1회만 호출한다
        assertThat(RECEIVED_PATHS).hasSize(1);

        mockMvc.perform(get("/api/v1/profile-files/" + fileId)
                        .header(HttpHeaders.AUTHORIZATION, hrToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("FAILED"))
                .andExpect(jsonPath("$.autoRetryCount").value(0))
                .andExpect(jsonPath("$.failure.code").value("AI_TIMEOUT"))
                .andExpect(jsonPath("$.failure.retryable").value(true));
    }

    @Test
    void AI_서버_연결_실패시_자동재시도_가능한_AI_CONNECTION_FAILED_예외를_던진다() throws Exception {
        int closedPort;
        try (ServerSocket socket = new ServerSocket(0)) {
            closedPort = socket.getLocalPort();
        }
        HttpAiNormalizeClient client = new HttpAiNormalizeClient(
                "http://localhost:" + closedPort,
                Duration.ofSeconds(1),
                Duration.ofSeconds(1),
                objectMapper,
                validator
        );

        assertThatThrownBy(() -> client.normalize(new AiNormalizeRequest("file-conn", "EMP-CONN", "# 내용")))
                .isInstanceOf(AiNormalizeException.class)
                .satisfies(ex -> {
                    AiNormalizeException normEx = (AiNormalizeException) ex;
                    assertThat(normEx.getCode()).isEqualTo("AI_CONNECTION_FAILED");
                    assertThat(normEx.isRetryable()).isTrue();
                    assertThat(normEx.isAutoRetryable()).isTrue();
                });
    }

    private String uploadAndGetFileId(String hrToken, String empId, String fileName, String markdown) throws Exception {
        MvcResult result = mockMvc.perform(multipart("/api/v1/profile-files")
                        .file(new MockMultipartFile("file", fileName, "text/markdown", markdown.getBytes(StandardCharsets.UTF_8)))
                        .param("employeeId", empId)
                        .header(HttpHeaders.AUTHORIZATION, hrToken))
                .andExpect(status().isAccepted())
                .andExpect(jsonPath("$.status").value("QUEUED"))
                .andReturn();
        return JsonPath.read(result.getResponse().getContentAsString(), "$.fileId");
    }

    private void awaitTerminalStatus(String fileId, String expectedStatus) throws InterruptedException {
        long deadline = System.nanoTime() + Duration.ofSeconds(10).toNanos();
        String lastStatus = null;
        while (System.nanoTime() < deadline) {
            lastStatus = jdbcTemplate.queryForObject(
                    "SELECT status FROM profile_file WHERE id = ?", String.class, fileId);
            if (List.of("REVIEW_REQUIRED", "COMPLETED", "FAILED").contains(lastStatus)) {
                break;
            }
            Thread.sleep(20);
        }
        assertThat(lastStatus).as("파일(%s) 최종 상태 불일치", fileId).isEqualTo(expectedStatus);
    }

    private static String readClasspath(String location) throws IOException {
        try (InputStream is = new ClassPathResource(location).getInputStream()) {
            return new String(is.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    private static String autoOnlyResponseJson(String fileId, String memberId) {
        return """
                {
                  "fileId": "%s",
                  "memberId": "%s",
                  "standardVersion": "",
                  "preprocessed": null,
                  "normalized": {
                    "summary": { "AUTO": 1, "HR": 0 },
                    "mentions": [
                      {
                        "mentionId": "%s:1:skills:0",
                        "rowId": "%s:1",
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
                      }
                    ]
                  }
                }
                """.formatted(fileId, memberId, fileId, fileId);
    }
}
