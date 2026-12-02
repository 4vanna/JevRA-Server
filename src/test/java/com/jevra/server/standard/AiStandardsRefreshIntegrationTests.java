package com.jevra.server.standard;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import com.jevra.server.TestcontainersConfiguration;
import com.jevra.server.auth.AccessTokenIssuer;
import com.jevra.server.user.Role;
import com.jevra.server.user.User;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
class AiStandardsRefreshIntegrationTests {

    private static final HttpServer MOCK_AI;
    private static final CopyOnWriteArrayList<String> RECEIVED_PATHS = new CopyOnWriteArrayList<>();
    private static final CopyOnWriteArrayList<String> RECEIVED_UPGRADES = new CopyOnWriteArrayList<>();
    private static final AtomicInteger RESPONSE_STATUS = new AtomicInteger(200);
    private static final AtomicInteger DELAY_MILLIS = new AtomicInteger(0);

    static {
        try {
            MOCK_AI = HttpServer.create(new InetSocketAddress("localhost", 0), 0);
            MOCK_AI.createContext("/", exchange -> {
                try {
                    Thread.sleep(DELAY_MILLIS.get());
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
                RECEIVED_PATHS.add(exchange.getRequestMethod() + " " + exchange.getRequestURI().getPath());
                String upgrade = exchange.getRequestHeaders().getFirst("Upgrade");
                if (upgrade != null) {
                    RECEIVED_UPGRADES.add(upgrade);
                }
                byte[] body = "{\"version\":\"v2\"}".getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().set("Content-Type", "application/json");
                exchange.sendResponseHeaders(RESPONSE_STATUS.get(), body.length);
                try (var out = exchange.getResponseBody()) {
                    out.write(body);
                }
            });
            MOCK_AI.setExecutor(Executors.newCachedThreadPool());
            MOCK_AI.start();
        } catch (IOException e) {
            throw new RuntimeException(e);
        }
    }

    @DynamicPropertySource
    static void registerProperties(DynamicPropertyRegistry registry) {
        registry.add("ai.server-url", () -> "http://localhost:" + MOCK_AI.getAddress().getPort());
        registry.add("jevra.standard.ai-refresh.mode", () -> "real");
    }

    @AfterAll
    static void stopServer() {
        MOCK_AI.stop(0);
    }

    @BeforeEach
    void resetServer() {
        RECEIVED_PATHS.clear();
        RECEIVED_UPGRADES.clear();
        RESPONSE_STATUS.set(200);
        DELAY_MILLIS.set(0);
    }

    @Autowired
    MockMvc mockMvc;

    @Autowired
    JdbcTemplate jdbcTemplate;

    @Autowired
    AccessTokenIssuer accessTokenIssuer;

    private String hrBearer() {
        User hr = new User(200L, "hr-refresh@sk.com", "hash", "HR", Role.HR, null);
        return "Bearer " + accessTokenIssuer.issue(hr);
    }

    @Test
    void 표준_등록과_별칭_변경_시_AI_refresh를_HTTP_1_1로_호출하고_실패해도_저장은_차단하지_않는다() throws Exception {
        String token = hrBearer();
        String suffix = UUID.randomUUID().toString().substring(0, 8);
        String decisionId = seedConfirmedDecision("DEC-REF-" + suffix, "CLIENT", "C01");

        // 1) 표준 신규 등록 -> AI refresh 호출
        mockMvc.perform(post("/api/v1/standard-entities")
                        .header(HttpHeaders.AUTHORIZATION, token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "type": "CLIENT",
                                  "name": "갱신테스트고객사-%s"
                                }
                                """.formatted(suffix)))
                .andExpect(status().isCreated());

        // 2) 별칭 추가 -> AI refresh 호출
        MvcResult aliasCreated = mockMvc.perform(post("/api/v1/standard-entities/CLIENT/C01/aliases")
                        .header(HttpHeaders.AUTHORIZATION, token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                { "aliasText": "갱신별칭-%s", "decisionId": "%s" }
                                """.formatted(suffix, decisionId)))
                .andExpect(status().isCreated())
                .andReturn();
        String aliasId = JsonPath.read(aliasCreated.getResponse().getContentAsString(), "$.aliasId");

        awaitReceived(2);
        assertThat(RECEIVED_PATHS).containsExactly(
                "POST /api/v1/standards/refresh",
                "POST /api/v1/standards/refresh"
        );
        assertThat(RECEIVED_UPGRADES).isEmpty();

        // 3) AI 서버가 500을 반환해도 별칭 비활성화는 204로 정상 커밋된다.
        RESPONSE_STATUS.set(500);
        mockMvc.perform(delete("/api/v1/aliases/" + aliasId)
                        .header(HttpHeaders.AUTHORIZATION, token))
                .andExpect(status().isNoContent());

        awaitReceived(3);
        assertThat(RECEIVED_PATHS).hasSize(3);
    }

    @Test
    void AI가_느려도_HR_응답은_AI_갱신을_기다리지_않는다() throws Exception {
        DELAY_MILLIS.set(3_000);
        String suffix = UUID.randomUUID().toString().substring(0, 8);
        String decisionId = seedConfirmedDecision("DEC-SLOW-" + suffix, "CLIENT", "C01");

        long started = System.nanoTime();
        mockMvc.perform(post("/api/v1/standard-entities/CLIENT/C01/aliases")
                        .header(HttpHeaders.AUTHORIZATION, hrBearer())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                { "aliasText": "느린AI별칭-%s", "decisionId": "%s" }
                                """.formatted(suffix, decisionId)))
                .andExpect(status().isCreated());
        long elapsedMillis = Duration.ofNanos(System.nanoTime() - started).toMillis();

        assertThat(elapsedMillis).isLessThan(2_000);
        assertThat(RECEIVED_PATHS).isEmpty();          // 응답 시점에는 AI가 아직 처리 중
        awaitReceived(1);                               // 통지는 뒤에서 결국 나간다
    }

    private String seedConfirmedDecision(String decisionId, String entityType, String standardId) {
        String key = UUID.randomUUID().toString().replace("-", "").substring(0, 12);
        String empId = "EMP_REF_" + key;
        String fileId = "file-ref-" + key;
        String jobId = "job-ref-" + key;
        String rowId = fileId + ":1";

        jdbcTemplate.update("""
                INSERT INTO users (email, password_hash, name, role)
                VALUES ('hr-refresh-seed@sk.com', 'hash', 'HR Refresh Seed', 'HR')
                ON CONFLICT (email) DO NOTHING
                """);
        Long actorUserId = jdbcTemplate.queryForObject(
                "SELECT id FROM users WHERE email = 'hr-refresh-seed@sk.com'",
                Long.class
        );

        jdbcTemplate.update("INSERT INTO employee (id, display_name) VALUES (?, ?)", empId, empId);
        jdbcTemplate.update("""
                INSERT INTO profile_file (id, employee_id, input_kind, file_name, storage_path, sha256, version, status, is_active, uploaded_by)
                VALUES (?, ?, 'MARKDOWN', 'seed.md', ?, ?, 1, 'REVIEW_REQUIRED', FALSE, ?)
                """, fileId, empId, "profiles/" + empId + "/" + fileId + ".md", key + key + key + key + "0000000000000000", actorUserId);
        jdbcTemplate.update("""
                INSERT INTO processing_job (id, file_id, attempt, status, graph_sync_status, deadline_at)
                VALUES (?, ?, 1, 'SUCCEEDED', 'NOT_REQUESTED', NOW() + INTERVAL '15 minutes')
                """, jobId, fileId);
        jdbcTemplate.update("""
                INSERT INTO source_row (id, file_id, employee_id, line, section, cells)
                VALUES (?, ?, ?, 1, 'project', '{}'::jsonb)
                """, rowId, fileId, empId);
        jdbcTemplate.update("""
                INSERT INTO decision_log (
                    id, job_id, source_row_id, mention_id, source_field, fragment_index,
                    raw_text, entity_type, standard_id, status, method, actor_user_id, is_latest
                )
                VALUES (?, ?, ?, ?, 'client', 0, 'seed-client', ?, ?, 'HR_CONFIRMED', 'HR', ?, TRUE)
                """, decisionId, jobId, rowId, rowId + ":client:0", entityType, standardId, actorUserId);
        return decisionId;
    }

    /** 통지는 별도 스레드에서 나가므로 AI(가짜 서버)가 받을 때까지 기다린다. */
    private static void awaitReceived(int count) throws InterruptedException {
        long deadline = System.nanoTime() + Duration.ofSeconds(10).toNanos();
        while (RECEIVED_PATHS.size() < count && System.nanoTime() < deadline) {
            Thread.sleep(20);
        }
    }
}
