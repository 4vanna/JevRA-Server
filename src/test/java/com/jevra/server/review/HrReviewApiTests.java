package com.jevra.server.review;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import com.jevra.server.TestcontainersConfiguration;
import com.jevra.server.ai.AiNormalizeClient;
import com.jevra.server.ai.AiNormalizeProperties;
import com.jevra.server.ai.AiNormalizeResult;
import com.jevra.server.ai.dto.AiNormalizeResponse;
import com.jevra.server.auth.AccessTokenIssuer;
import com.jevra.server.graph.CareerGraph;
import com.jevra.server.profile.ProfileAutoCompletionHandler;
import com.jevra.server.profile.ProfileFileRepository;
import com.jevra.server.profile.ProfileNormalizationResultHandler;
import com.jevra.server.profile.ProfileNormalizationService;
import com.jevra.server.profile.storage.ProfileFileStorage;
import com.jevra.server.user.Role;
import com.jevra.server.user.User;
import com.jevra.server.user.UserRepository;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * #65 (JEV-135) 통합 검증:
 * <ul>
 *   <li>HR 전용 묶음 검토 목록/상세/일괄 처리(APPROVE·OVERRIDE/CORRECT·NEW_STANDARD/REGISTER_NEW·EXCLUDE) 및 낙관적 잠금(409)</li>
 *   <li>개별 검토 대기 목록(비묶음 TEAM·PROJECT·CLIENT 포함), 판정 상세, 개별 정정·철회(WITHDRAW/REVERT), 공식 프로젝트 관계 승인(CLIENT·DOMAIN·SKILL), 이력 조회</li>
 *   <li>동일 트랜잭션 {@code entity_alias} 동기화, AI-002({@code /api/v1/normalize/hr-decisions}) 및 AI-005({@code /api/v1/standards/refresh}) 실 HTTP 연동</li>
 *   <li>파일 검토 대기 0건 도달 시 확정 경력 테이블 반영(EXCLUDED/REVIEW_REQUIRED 제외), {@code COMPLETED} 전환, #56 후속 훅 호출 및 {@link ConfirmedCareerGraphBuilder} 그래프 조립</li>
 *   <li>비 HR 역할(PM·TEAM_LEAD·EMPLOYEE) 403 차단 및 다형 {@code standardId} 422 검증</li>
 * </ul>
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import({TestcontainersConfiguration.class, HrReviewApiTests.HookRecorderConfig.class})
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class HrReviewApiTests {

    private record FakeResponse(int status, String body) {
    }

    private static final HttpServer FAKE_AI;
    private static final CopyOnWriteArrayList<String> HR_DECISION_REQUESTS = new CopyOnWriteArrayList<>();
    private static final CopyOnWriteArrayList<String> REFRESH_REQUESTS = new CopyOnWriteArrayList<>();
    private static final AtomicReference<Function<String, FakeResponse>> HR_DECISION_HANDLER =
            new AtomicReference<>(body -> new FakeResponse(200, "{\"saved\":1,\"skipped\":[],\"aliases\":[]}"));
    private static final CopyOnWriteArrayList<ConfirmedCareerHook.ConfirmedCareerEvent> HOOK_EVENTS =
            new CopyOnWriteArrayList<>();
    private static final AtomicInteger SEQ = new AtomicInteger(100);

    static {
        try {
            FAKE_AI = HttpServer.create(new InetSocketAddress("localhost", 0), 0);
            FAKE_AI.createContext("/api/v1/normalize/hr-decisions", exchange -> {
                String reqBody = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
                HR_DECISION_REQUESTS.add(reqBody);
                FakeResponse resp = HR_DECISION_HANDLER.get().apply(reqBody);
                writeJson(exchange, resp.status(), resp.body());
            });
            FAKE_AI.createContext("/api/v1/standards/refresh", exchange -> {
                String reqBody = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
                REFRESH_REQUESTS.add(reqBody);
                writeJson(exchange, 200, "{\"status\":\"ok\",\"reloaded\":true}");
            });
            FAKE_AI.setExecutor(Executors.newCachedThreadPool());
            FAKE_AI.start();
        } catch (IOException e) {
            throw new RuntimeException(e);
        }
    }

    private static void writeJson(com.sun.net.httpserver.HttpExchange exchange, int status, String body)
            throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "application/json");
        exchange.sendResponseHeaders(status, bytes.length);
        try (var out = exchange.getResponseBody()) {
            out.write(bytes);
        }
    }

    @DynamicPropertySource
    static void registerProperties(DynamicPropertyRegistry registry) {
        String baseUrl = "http://localhost:" + FAKE_AI.getAddress().getPort();
        registry.add("ai.server-url", () -> baseUrl);
        registry.add("jevra.review.ai-hr-decisions.mode", () -> "real");
        registry.add("jevra.review.ai-hr-decisions.connect-timeout", () -> "2s");
        registry.add("jevra.review.ai-hr-decisions.read-timeout", () -> "5s");
        registry.add("jevra.standard.ai-refresh.mode", () -> "real");
        registry.add("jevra.standard.ai-refresh.connect-timeout", () -> "2s");
        registry.add("jevra.standard.ai-refresh.read-timeout", () -> "5s");
        registry.add("jevra.review.graph-sync.enabled", () -> "false");
    }

    @AfterAll
    static void stopServer() {
        FAKE_AI.stop(0);
    }

    @TestConfiguration
    static class HookRecorderConfig {
        @Bean
        @Primary
        ConfirmedCareerHook recordingConfirmedCareerHook() {
            return HOOK_EVENTS::add;
        }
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
    ConfirmedCareerGraphBuilder graphBuilder;

    @Autowired
    ProfileFileRepository profileFileRepository;

    @Autowired
    ProfileFileStorage profileFileStorage;

    @Autowired
    org.springframework.transaction.support.TransactionTemplate transactionTemplate;

    @Autowired
    org.springframework.beans.factory.ObjectProvider<ProfileNormalizationResultHandler> resultHandlerProvider;

    @Autowired
    org.springframework.beans.factory.ObjectProvider<ProfileAutoCompletionHandler> autoCompletionHandlerProvider;

    @BeforeEach
    void resetState() {
        HR_DECISION_REQUESTS.clear();
        REFRESH_REQUESTS.clear();
        HOOK_EVENTS.clear();
        HR_DECISION_HANDLER.set(body -> new FakeResponse(200, "{\"saved\":1,\"skipped\":[],\"aliases\":[]}"));
    }

    @Test
    void 비HR_역할은_모든_HR_검토_엔드포인트에서_403으로_차단된다() throws Exception {
        String pmToken = bearerFor(Role.PM, null);
        String leadToken = bearerFor(Role.TEAM_LEAD, null);
        String empToken = bearerFor(Role.EMPLOYEE, null);

        // 미인증 -> 401
        mockMvc.perform(get("/api/v1/review-clusters"))
                .andExpect(status().isUnauthorized());

        for (String token : List.of(pmToken, leadToken, empToken)) {
            mockMvc.perform(get("/api/v1/review-clusters").header(HttpHeaders.AUTHORIZATION, token))
                    .andExpect(status().isForbidden());
            mockMvc.perform(get("/api/v1/review-clusters/rc-any").header(HttpHeaders.AUTHORIZATION, token))
                    .andExpect(status().isForbidden());
            mockMvc.perform(post("/api/v1/review-clusters/rc-any/resolve")
                            .header(HttpHeaders.AUTHORIZATION, token)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"action\":\"APPROVE\",\"standardId\":\"SK-001\",\"expectedVersion\":1}"))
                    .andExpect(status().isForbidden());
            mockMvc.perform(get("/api/v1/reviews").header(HttpHeaders.AUTHORIZATION, token))
                    .andExpect(status().isForbidden());
            mockMvc.perform(get("/api/v1/decisions/dec-any").header(HttpHeaders.AUTHORIZATION, token))
                    .andExpect(status().isForbidden());
            mockMvc.perform(post("/api/v1/decisions/dec-any/reviews")
                            .header(HttpHeaders.AUTHORIZATION, token)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"action\":\"APPROVE\",\"standardId\":\"SK-001\"}"))
                    .andExpect(status().isForbidden());
            mockMvc.perform(get("/api/v1/decisions/dec-any/history").header(HttpHeaders.AUTHORIZATION, token))
                    .andExpect(status().isForbidden());
        }
    }

    @Test
    void 묶음_승인시_일괄확정_별칭동기화_AI연동_확정경력투영_및_56훅이_동작한다() throws Exception {
        String hrToken = bearerFor(Role.HR, null);
        String suffix = uniqueTag();

        // 1) 표준 마스터 시드
        String skillK8s = seedSkill("Kubernetes-" + suffix);
        String skillJava = seedSkill("Java-" + suffix);
        String skillExcluded = seedSkill("ExcludedSkill-" + suffix);
        String roleId = seedRole("BackendDeveloper-" + suffix);
        String projectId = seedProject("차세대플랫폼-" + suffix);
        String clientId = seedClient("에스케이텔레콤-" + suffix);
        String domainId = seedDomain("통신-" + suffix);
        String jobId = seedJob("소프트웨어엔지니어-" + suffix);
        String jobGradeId = seedJobGrade("시니어-" + suffix);
        String skillsetId = seedSkillset(jobId, "백엔드스킬셋-" + suffix);
        String memberSkillId = seedMemberSkill("클라우드-" + suffix, "컨테이너-" + suffix);
        String certId = seedCertification("정보처리기사-" + suffix);

        // 2) 직원 2명 및 파일 2건 생성
        String emp1 = seedEmployee("김확정-" + suffix);
        String emp2 = seedEmployee("이대기-" + suffix);
        String file1 = seedProfileFile(emp1, 1, "REVIEW_REQUIRED");
        String job1 = seedProcessingJob(file1);
        String file2 = seedProfileFile(emp2, 1, "REVIEW_REQUIRED");
        String job2 = seedProcessingJob(file2);

        // 3) file1의 source_row + AUTO_CONFIRMED/EXCLUDED 판정 + 공유 클러스터(SKILL "k8s-...") 1건
        String rowCareer = seedSourceRow(file1, emp1, 1, "profile_career", null,
                "{\"total_years\":\"8.5\",\"tenure_years\":\"3.0\"}");
        String rowProject = seedSourceRow(file1, emp1, 10, "project", "수행이력",
                "{\"period\":\"2023.01 ~ 2024.06\",\"achievement\":\"MSA 전환 및 무중단 배포\"}");
        String rowJob = seedSourceRow(file1, emp1, 20, "profile_job", null,
                "{\"level\":\"4\",\"career_months\":\"48\",\"granted_date\":\"2023-05-01\"}");
        String rowMemberSkill = seedSourceRow(file1, emp1, 30, "member_skill", null,
                "{\"category\":\"클라우드\",\"level\":\"4\",\"experience_months\":\"36\"}");
        String rowCert = seedSourceRow(file1, emp1, 40, "certification", null,
                "{\"acquired_date\":\"2022-08-15\",\"issuer\":\"한국산업인력공단\"}");
        String rowComp = seedSourceRow(file1, emp1, 50, "core_competency", null,
                "{\"sentence\":\"대규모 트래픽 분산 시스템 아키텍처 설계\"}");
        String rowExp = seedSourceRow(file1, emp1, 60, "expert_activity", null,
                "{\"title\":\"사내 쿠버네티스 세미나\",\"scope\":\"INTERNAL\",\"activity_type\":\"LECTURE\",\"period\":\"2024.03 ~ 2024.03\"}");
        String rowAward = seedSourceRow(file1, emp1, 70, "award", null,
                "{\"title\":\"우수 아키텍트상\",\"award_date\":\"2024-11-01\",\"awarded_by\":\"CTO\"}");

        // file1 AUTO_CONFIRMED 판정들
        seedDecision(job1, rowProject, null, "m-" + suffix + "-p1", "project", 0,
                "차세대플랫폼", "PROJECT", projectId, "AUTO_CONFIRMED", null, "0.9700", "[]", null);
        seedDecision(job1, rowProject, null, "m-" + suffix + "-r1", "role", 0,
                "백엔드개발", "ROLE", roleId, "AUTO_CONFIRMED", null, "0.9600", "[]", null);
        seedDecision(job1, rowProject, null, "m-" + suffix + "-s1", "skill", 0,
                "Java", "SKILL", skillJava, "AUTO_CONFIRMED", null, "0.9900", "[]", null);
        // file1 EXCLUDED 판정 (확정 테이블에 절대 반영되면 안 됨!)
        seedDecision(job1, rowProject, null, "m-" + suffix + "-ex1", "skill", 2,
                "제외기술", "SKILL", null, "EXCLUDED", null, "0.2000", "[]", null);
        seedDecision(job1, rowJob, null, "m-" + suffix + "-jg1", "job_grade", 0,
                "시니어", "JOB_GRADE", jobGradeId, "AUTO_CONFIRMED", null, "0.9500", "[]", null);
        seedDecision(job1, rowJob, null, "m-" + suffix + "-ss1", "skillset", 0,
                "백엔드스킬셋", "SKILLSET", skillsetId, "AUTO_CONFIRMED", null, "0.9500", "[]", null);
        seedDecision(job1, rowMemberSkill, null, "m-" + suffix + "-ms1", "member_skill", 0,
                "컨테이너", "MEMBER_SKILL", memberSkillId, "AUTO_CONFIRMED", null, "0.9400", "[]", null);
        seedDecision(job1, rowCert, null, "m-" + suffix + "-c1", "cert", 0,
                "정보처리기사", "CERTIFICATION", certId, "AUTO_CONFIRMED", null, "0.9800", "[]", null);

        // 공유 REVIEW_CLUSTER (emp1 + emp2)
        String clusterKey = "k8s" + suffix.toLowerCase();
        String clusterId = seedCluster("SKILL", clusterKey, "K8S-" + suffix, 2, 2);
        String candidatesJson = "[{\"standardId\":\"" + skillK8s + "\",\"standardName\":\"Kubernetes-" + suffix
                + "\",\"probability\":0.82}]";
        String mentionId1 = "m-" + suffix + "-k1";
        String mentionId2 = "m-" + suffix + "-k2";
        String dec1 = seedDecision(job1, rowProject, clusterId, mentionId1, "skill", 1,
                "K8S-" + suffix, "SKILL", null, "REVIEW_REQUIRED", "LOW_CONFIDENCE", "0.7200",
                candidatesJson,
                "{\"mentionId\":\"" + mentionId1 + "\",\"type\":\"SKILL\",\"raw\":\"K8S-" + suffix
                        + "\",\"key\":\"" + clusterKey + "\",\"context\":{}}");

        // file2에는 공유 클러스터 1건 + 추가 미결 1건(비클러스터링 CLIENT)
        String rowFile2 = seedSourceRow(file2, emp2, 10, "project", "수행이력",
                "{\"period\":\"2024.01 ~ 2024.12\"}");
        seedDecision(job2, rowFile2, null, "m-" + suffix + "-f2p", "project", 0,
                "차세대플랫폼", "PROJECT", projectId, "AUTO_CONFIRMED", null, "0.9600", "[]", null);
        String dec2 = seedDecision(job2, rowFile2, clusterId, mentionId2, "skill", 0,
                "k8s-" + suffix, "SKILL", null, "REVIEW_REQUIRED", "LOW_CONFIDENCE", "0.7100",
                candidatesJson,
                "{\"mentionId\":\"" + mentionId2 + "\",\"type\":\"SKILL\",\"raw\":\"k8s-" + suffix
                        + "\",\"key\":\"" + clusterKey + "\",\"context\":{}}");
        seedDecision(job2, rowFile2, null, "m-" + suffix + "-f2c", "client", 0,
                "SKT미결-" + suffix, "CLIENT", null, "REVIEW_REQUIRED", "NEW", "0.4500", "[]", null);

        // AI-002가 추가 문맥 별칭 + EXCLUDED(무시되어야 함)를 응답하도록 설정
        String extraLookupKey = "kube" + suffix.toLowerCase();
        HR_DECISION_HANDLER.set(reqBody -> new FakeResponse(200, """
                {
                  "saved": 2,
                  "skipped": [],
                  "aliases": [
                    {
                      "mentionId": "%s",
                      "entityType": "SKILL",
                      "aliasText": "쿠버네티스-%s",
                      "lookupKey": "%s",
                      "contextKey": "",
                      "standardId": "%s"
                    },
                    {
                      "mentionId": "%s",
                      "entityType": "SKILL",
                      "aliasText": "무시대상",
                      "lookupKey": "ignored%s",
                      "contextKey": "",
                      "standardId": "EXCLUDED"
                    }
                  ]
                }
                """.formatted(mentionId1, suffix, extraLookupKey, skillK8s, mentionId2, suffix.toLowerCase())));

        // 4) API-027 목록 조회 + 검색어/상태 필터 + 요약 검증
        mockMvc.perform(get("/api/v1/review-clusters")
                        .param("status", "PENDING")
                        .param("entityType", "SKILL")
                        .param("q", "K8S-" + suffix)
                        .header(HttpHeaders.AUTHORIZATION, hrToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalElements").value(1))
                .andExpect(jsonPath("$.summary.pending").value(1))
                .andExpect(jsonPath("$.items[0].clusterId").value(clusterId))
                .andExpect(jsonPath("$.items[0].mentionCount").value(2))
                .andExpect(jsonPath("$.items[0].employeeCount").value(2))
                .andExpect(jsonPath("$.items[0].topSuggestions[0].standardId").value(skillK8s));

        // 5) API-028 상세 조회 검증
        mockMvc.perform(get("/api/v1/review-clusters/{clusterId}", clusterId)
                        .header(HttpHeaders.AUTHORIZATION, hrToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.clusterId").value(clusterId))
                .andExpect(jsonPath("$.version").value(1))
                .andExpect(jsonPath("$.fileIds.length()").value(2))
                .andExpect(jsonPath("$.mentions.length()").value(2))
                .andExpect(jsonPath("$.suggestions[0].standardId").value(skillK8s));

        // 6) 낙관적 잠금 충돌 -> 409
        mockMvc.perform(post("/api/v1/review-clusters/{clusterId}/resolve", clusterId)
                        .header(HttpHeaders.AUTHORIZATION, hrToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"action":"APPROVE","standardId":"%s","expectedVersion":99}
                                """.formatted(skillK8s)))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("REVIEW_CLUSTER_VERSION_CONFLICT"))
                .andExpect(jsonPath("$.currentVersion").value(1));

        // 7) 존재하지 않는 standardId -> 422
        mockMvc.perform(post("/api/v1/review-clusters/{clusterId}/resolve", clusterId)
                        .header(HttpHeaders.AUTHORIZATION, hrToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"action":"APPROVE","standardId":"SK-999999","expectedVersion":1}
                                """))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.code").value("STANDARD_ENTITY_NOT_FOUND"));

        // 8) 정상 묶음 APPROVE 실행
        MvcResult resolveResult = mockMvc.perform(post("/api/v1/review-clusters/{clusterId}/resolve", clusterId)
                        .header(HttpHeaders.AUTHORIZATION, hrToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"action":"APPROVE","standardId":"%s","expectedVersion":1,"reason":"Kubernetes 표준 확정"}
                                """.formatted(skillK8s)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.clusterId").value(clusterId))
                .andExpect(jsonPath("$.status").value("CONFIRMED"))
                .andExpect(jsonPath("$.resolvedStandardId").value(skillK8s))
                .andExpect(jsonPath("$.version").value(2))
                .andExpect(jsonPath("$.updatedDecisionCount").value(2))
                .andExpect(jsonPath("$.aliasId").isNotEmpty())
                .andExpect(jsonPath("$.completedFileIds.length()").value(1))
                .andExpect(jsonPath("$.completedFileIds[0]").value(file1))
                .andExpect(jsonPath("$.catalogVersion").isNotEmpty())
                .andReturn();

        String aliasId = JsonPath.read(resolveResult.getResponse().getContentAsString(), "$.aliasId");

        // 이미 완료된 묶음 재처리 -> 409
        mockMvc.perform(post("/api/v1/review-clusters/{clusterId}/resolve", clusterId)
                        .header(HttpHeaders.AUTHORIZATION, hrToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"action":"APPROVE","standardId":"%s","expectedVersion":2}
                                """.formatted(skillK8s)))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("REVIEW_CLUSTER_ALREADY_RESOLVED"));

        // 9) DB 검증: append-only decision_log + entity_alias (기본 + AI-002 보강, EXCLUDED 제외)
        assertThat(jdbcTemplate.queryForObject(
                "SELECT is_latest FROM decision_log WHERE id = ?", Boolean.class, dec1)).isFalse();
        assertThat(jdbcTemplate.queryForObject(
                "SELECT is_latest FROM decision_log WHERE id = ?", Boolean.class, dec2)).isFalse();
        assertThat(jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM decision_log WHERE review_cluster_id = ? AND is_latest = TRUE AND status = 'HR_CONFIRMED' AND standard_id = ?",
                Integer.class, clusterId, skillK8s)).isEqualTo(2);

        // 묶음 카운트 유지 검증 (CONFIRMED 탭에서도 mention_count=2, employee_count=2 유지)
        Map<String, Object> resolvedCluster = jdbcTemplate.queryForMap(
                "SELECT status, mention_count, employee_count, resolved_standard_id FROM review_cluster WHERE id = ?",
                clusterId);
        assertThat(resolvedCluster.get("status")).isEqualTo("CONFIRMED");
        assertThat(resolvedCluster.get("mention_count")).isEqualTo(2);
        assertThat(resolvedCluster.get("employee_count")).isEqualTo(2);

        assertThat(jdbcTemplate.queryForObject(
                "SELECT is_active FROM entity_alias WHERE id = ?", Boolean.class, aliasId)).isTrue();
        assertThat(jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM entity_alias WHERE entity_type = 'SKILL' AND lookup_key = ? AND standard_id = ? AND is_active = TRUE",
                Integer.class, extraLookupKey, skillK8s)).isEqualTo(1);
        assertThat(jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM entity_alias WHERE lookup_key = ?",
                Integer.class, "ignored" + suffix.toLowerCase())).isEqualTo(0);

        // 10) AI-005 & AI-002 실 HTTP 호출 검증
        assertThat(REFRESH_REQUESTS).isNotEmpty();
        assertThat(HR_DECISION_REQUESTS).hasSize(1);
        JsonNode aiPayload = objectMapper.readTree(HR_DECISION_REQUESTS.get(0));
        assertThat(aiPayload.get("decisions").size()).isEqualTo(2);
        assertThat(aiPayload.get("decisions").get(0).get("decision").asString()).isEqualTo(skillK8s);

        // 11) 파일 상태 및 확정 경력 테이블 반영 검증:
        // file1 -> COMPLETED + is_active=true + 확정 경력 투영 완료
        Map<String, Object> file1Row = jdbcTemplate.queryForMap(
                "SELECT status, is_active FROM profile_file WHERE id = ?", file1);
        assertThat(file1Row.get("status")).isEqualTo("COMPLETED");
        assertThat(file1Row.get("is_active")).isEqualTo(true);
        assertThat(jdbcTemplate.queryForObject(
                "SELECT graph_sync_status FROM processing_job WHERE id = ?", String.class, job1))
                .isEqualTo("PENDING");

        assertThat(jdbcTemplate.queryForObject(
                "SELECT total_years FROM profile_career WHERE employee_id = ?", Double.class, emp1))
                .isEqualTo(8.5);
        assertThat(jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM participation WHERE employee_id = ? AND project_id = ? AND is_active = TRUE",
                Integer.class, emp1, projectId)).isEqualTo(1);
        assertThat(jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM participation_role pr JOIN participation p ON p.id = pr.participation_id WHERE p.employee_id = ? AND pr.role_id = ?",
                Integer.class, emp1, roleId)).isEqualTo(1);
        // Java(AUTO) + K8S(HR_CONFIRMED) 2건만 투영, EXCLUDED 판정은 미투영
        List<String> projectedSkills = jdbcTemplate.queryForList("""
                SELECT ps.skill_id
                FROM participation_skill ps
                JOIN participation p ON p.id = ps.participation_id
                WHERE p.employee_id = ?
                ORDER BY ps.skill_id
                """, String.class, emp1);
        assertThat(projectedSkills).containsExactlyInAnyOrder(skillJava, skillK8s);
        assertThat(projectedSkills).doesNotContain(skillExcluded);

        assertThat(jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM employee_job_skillset WHERE employee_id = ? AND skillset_id = ? AND job_grade_id = ? AND is_active = TRUE",
                Integer.class, emp1, skillsetId, jobGradeId)).isEqualTo(1);
        assertThat(jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM employee_skill WHERE employee_id = ? AND member_skill_id = ? AND is_active = TRUE",
                Integer.class, emp1, memberSkillId)).isEqualTo(1);
        assertThat(jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM employee_certification WHERE employee_id = ? AND certification_id = ? AND is_active = TRUE",
                Integer.class, emp1, certId)).isEqualTo(1);
        assertThat(jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM core_competency WHERE employee_id = ? AND is_active = TRUE",
                Integer.class, emp1)).isEqualTo(1);
        assertThat(jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM expert_activity WHERE employee_id = ? AND is_active = TRUE",
                Integer.class, emp1)).isEqualTo(1);
        assertThat(jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM award WHERE employee_id = ? AND is_active = TRUE",
                Integer.class, emp1)).isEqualTo(1);

        // file2 -> 미결 CLIENT 1건 남았으므로 REVIEW_REQUIRED 유지, 확정 테이블 0건
        Map<String, Object> file2Row = jdbcTemplate.queryForMap(
                "SELECT status, is_active FROM profile_file WHERE id = ?", file2);
        assertThat(file2Row.get("status")).isEqualTo("REVIEW_REQUIRED");
        assertThat(file2Row.get("is_active")).isEqualTo(false);
        assertThat(jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM participation WHERE employee_id = ? AND is_active = TRUE",
                Integer.class, emp2)).isEqualTo(0);

        // 12) #56 후속 훅 호출 & ConfirmedCareerGraphBuilder 조립 검증
        assertThat(HOOK_EVENTS).hasSize(1);
        assertThat(HOOK_EVENTS.get(0).fileId()).isEqualTo(file1);
        assertThat(HOOK_EVENTS.get(0).employeeId()).isEqualTo(emp1);
        assertThat(HOOK_EVENTS.get(0).latestJobId()).isEqualTo(job1);

        CareerGraph graph = graphBuilder.buildForEmployee(emp1).orElseThrow();
        assertThat(graph.employee().employeeId()).isEqualTo(emp1);
        assertThat(graph.employee().careerYears()).isEqualTo(8.5);
        assertThat(graph.employee().jobIds()).containsExactly(jobId);
        assertThat(graph.employee().skillsetIds()).containsExactly(skillsetId);
        assertThat(graph.participations()).hasSize(1);
        assertThat(graph.participations().get(0).project().projectId()).isEqualTo(projectId);
        assertThat(graph.participations().get(0).roleIds()).containsExactly(roleId);
        assertThat(graph.participations().get(0).skillIds()).containsExactlyInAnyOrder(skillJava, skillK8s);
        assertThat(graph.skills()).extracting(link -> link.skill().skillId())
                .contains(skillJava, skillK8s, memberSkillId);

        // (미사용 변수는 다음 공식 관계 테스트용 시드 검증으로 방지)
        assertThat(clientId).isNotBlank();
        assertThat(domainId).isNotBlank();
        assertThat(rowCareer).isNotBlank();
        assertThat(rowComp).isNotBlank();
        assertThat(rowExp).isNotBlank();
        assertThat(rowAward).isNotBlank();
    }

    @Test
    void 묶음_신규표준등록과_대상밖제외가_정상_동작한다() throws Exception {
        String hrToken = bearerFor(Role.HR, null);
        String suffix = uniqueTag();
        String emp = seedEmployee("박신규-" + suffix);
        String fileId = seedProfileFile(emp, 1, "REVIEW_REQUIRED");
        String jobId = seedProcessingJob(fileId);
        String rowId = seedSourceRow(fileId, emp, 5, "project", null, "{}");

        // 묶음 1: REGISTER_NEW (NEW_STANDARD 별칭)
        String newClusterKey = "rustlang" + suffix.toLowerCase();
        String newClusterId = seedCluster("SKILL", newClusterKey, "RustLang-" + suffix, 1, 1);
        seedDecision(jobId, rowId, newClusterId, "m-new-" + suffix, "skill", 0,
                "RustLang-" + suffix, "SKILL", null, "REVIEW_REQUIRED", "NEW", "0.4000", "[]", null);

        // 묶음 2: EXCLUDE
        String exClusterKey = "nontech" + suffix.toLowerCase();
        String exClusterId = seedCluster("SKILL", exClusterKey, "기타업무-" + suffix, 1, 1);
        seedDecision(jobId, rowId, exClusterId, "m-ex-" + suffix, "skill", 1,
                "기타업무-" + suffix, "SKILL", null, "REVIEW_REQUIRED", "UNDECIDABLE", "0.2000", "[]", null);

        // 1) REGISTER_NEW로 신규 표준 생성 + 확정
        String createdSkillName = "Rust-" + suffix;
        MvcResult newRes = mockMvc.perform(post("/api/v1/review-clusters/{clusterId}/resolve", newClusterId)
                        .header(HttpHeaders.AUTHORIZATION, hrToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "action": "REGISTER_NEW",
                                  "expectedVersion": 1,
                                  "newEntity": {"name": "%s", "attributes": {"kind": "Language"}},
                                  "reason": "신규 표준 기술 등록"
                                }
                                """.formatted(createdSkillName)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("CONFIRMED"))
                .andExpect(jsonPath("$.resolvedStandardId").isNotEmpty())
                .andExpect(jsonPath("$.resolvedStandardName").value(createdSkillName))
                .andExpect(jsonPath("$.completedFileIds.length()").value(0))
                .andReturn();

        String newStdId = JsonPath.read(newRes.getResponse().getContentAsString(), "$.resolvedStandardId");
        assertThat(jdbcTemplate.queryForObject("SELECT name FROM skill WHERE id = ?", String.class, newStdId))
                .isEqualTo(createdSkillName);

        // 2) EXCLUDE: 사유 누락 시 400
        mockMvc.perform(post("/api/v1/review-clusters/{clusterId}/resolve", exClusterId)
                        .header(HttpHeaders.AUTHORIZATION, hrToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"action\":\"EXCLUDE\",\"expectedVersion\":1}"))
                .andExpect(status().isBadRequest());

        // 3) EXCLUDE 정상 처리: AI가 standardId="EXCLUDED" 별칭을 돌려줘도 entity_alias에 생성 금지 + 파일 완료 전환
        HR_DECISION_HANDLER.set(reqBody -> new FakeResponse(200, """
                {
                  "saved": 1,
                  "skipped": [],
                  "aliases": [
                    {
                      "mentionId": "m-ex-%s",
                      "entityType": "SKILL",
                      "aliasText": "기타업무-%s",
                      "lookupKey": "%s",
                      "contextKey": "",
                      "standardId": "EXCLUDED"
                    }
                  ]
                }
                """.formatted(suffix, suffix, exClusterKey)));

        mockMvc.perform(post("/api/v1/review-clusters/{clusterId}/resolve", exClusterId)
                        .header(HttpHeaders.AUTHORIZATION, hrToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"action":"EXCLUDE","expectedVersion":1,"reason":"정규화 대상 아님"}
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("EXCLUDED"))
                .andExpect(jsonPath("$.resolvedStandardId").isEmpty())
                .andExpect(jsonPath("$.aliasId").isEmpty())
                .andExpect(jsonPath("$.completedFileIds[0]").value(fileId));

        assertThat(jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM entity_alias WHERE cluster_id = ?", Integer.class, exClusterId))
                .isEqualTo(0);
        assertThat(jdbcTemplate.queryForObject(
                "SELECT status FROM profile_file WHERE id = ?", String.class, fileId))
                .isEqualTo("COMPLETED");
    }

    @Test
    void 개별판정_검토_공식프로젝트관계승인_철회_이력조회_및_재업로드시_공식관계보존이_동작한다() throws Exception {
        String hrToken = bearerFor(Role.HR, null);
        String suffix = uniqueTag();

        String projectId = seedProject("금융차세대-" + suffix);
        String clientId = seedClient("신한은행-" + suffix);
        String domainId = seedDomain("금융-" + suffix);
        String skillId = seedSkill("SpringBoot-" + suffix);
        String roleId = seedRole("아키텍트-" + suffix);

        String emp = seedEmployee("최개별-" + suffix);
        String fileV1 = seedProfileFile(emp, 1, "REVIEW_REQUIRED");
        String jobV1 = seedProcessingJob(fileV1);
        String rowV1 = seedSourceRow(fileV1, emp, 12, "project", "수행이력",
                "{\"period\":\"2024.01 ~ 2024.12\"}");

        // AUTO PROJECT + 비클러스터링 CLIENT + DOMAIN + SKILL 각 1건씩 REVIEW_REQUIRED
        seedDecision(jobV1, rowV1, null, "m-p-" + suffix, "project", 0,
                "금융차세대", "PROJECT", projectId, "AUTO_CONFIRMED", null, "0.9500", "[]", null);
        String clientDecId = seedDecision(jobV1, rowV1, null, "m-cl-" + suffix, "client", 0,
                "신한銀-" + suffix, "CLIENT", null, "REVIEW_REQUIRED", "NEW", "0.6000", "[]", null);
        String domainClusterId = seedCluster("DOMAIN", "fin" + suffix.toLowerCase(), "핀테크-" + suffix, 1, 1);
        String domainDecId = seedDecision(jobV1, rowV1, domainClusterId, "m-dm-" + suffix, "domain", 0,
                "핀테크-" + suffix, "DOMAIN", null, "REVIEW_REQUIRED", "LOW_CONFIDENCE", "0.6500", "[]", null);
        String skillDecId = seedDecision(jobV1, rowV1, null, "m-sk-" + suffix, "skill", 0,
                "스프링부트-" + suffix, "SKILL", null, "REVIEW_REQUIRED", "LOW_CONFIDENCE", "0.7000", "[]", null);
        String roleDecId = seedDecision(jobV1, rowV1, null, "m-rl-" + suffix, "role", 0,
                "SA-" + suffix, "ROLE", null, "REVIEW_REQUIRED", "NEW", "0.5000", "[]", null);

        // 1) GET /api/v1/reviews — 비묶음 CLIENT 포함 4건 조회 + 필터 검증
        mockMvc.perform(get("/api/v1/reviews")
                        .param("fileId", fileV1)
                        .header(HttpHeaders.AUTHORIZATION, hrToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalElements").value(4));

        mockMvc.perform(get("/api/v1/reviews")
                        .param("fileId", fileV1)
                        .param("entityType", "CLIENT")
                        .param("hrReason", "NEW")
                        .header(HttpHeaders.AUTHORIZATION, hrToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalElements").value(1))
                .andExpect(jsonPath("$.items[0].decisionId").value(clientDecId))
                .andExpect(jsonPath("$.items[0].reviewClusterId").isEmpty());

        // 2) GET /api/v1/decisions/{decisionId} 상세 조회
        mockMvc.perform(get("/api/v1/decisions/{decisionId}", clientDecId)
                        .header(HttpHeaders.AUTHORIZATION, hrToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.decisionId").value(clientDecId))
                .andExpect(jsonPath("$.entityType").value("CLIENT"))
                .andExpect(jsonPath("$.sourceRow.sourceRowId").value(rowV1));

        // 3) 잘못된 공식 프로젝트 관계 요청 -> 422
        mockMvc.perform(post("/api/v1/decisions/{decisionId}/reviews", clientDecId)
                        .header(HttpHeaders.AUTHORIZATION, hrToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "action": "APPROVE",
                                  "standardId": "%s",
                                  "approveOfficialRelation": true,
                                  "approvedProjectId": "%s"
                                }
                                """.formatted(clientId, projectId)))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.code").value("INVALID_OFFICIAL_RELATION"));

        mockMvc.perform(post("/api/v1/decisions/{decisionId}/reviews", roleDecId)
                        .header(HttpHeaders.AUTHORIZATION, hrToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "action": "APPROVE",
                                  "standardId": "%s",
                                  "approveOfficialRelation": true,
                                  "approvedProjectId": "%s"
                                }
                                """.formatted(roleId, projectId)))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.code").value("INVALID_OFFICIAL_RELATION"));

        // 4) CLIENT 공식 관계 승인 (CORRECT 별칭 사용 -> OVERRIDE)
        MvcResult clientRes = mockMvc.perform(post("/api/v1/decisions/{decisionId}/reviews", clientDecId)
                        .header(HttpHeaders.AUTHORIZATION, hrToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "action": "CORRECT",
                                  "standardId": "%s",
                                  "reason": "신한은행 최종 고객사 공식 승인",
                                  "approveOfficialRelation": true,
                                  "approvedProjectId": "%s",
                                  "approvedClientKind": "FINAL_CUSTOMER"
                                }
                                """.formatted(clientId, projectId)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("HR_CONFIRMED"))
                .andExpect(jsonPath("$.officialRelationApproved").value(true))
                .andExpect(jsonPath("$.approvedProjectId").value(projectId))
                .andExpect(jsonPath("$.approvedClientKind").value("FINAL_CUSTOMER"))
                .andExpect(jsonPath("$.fileCompleted").value(false))
                .andReturn();
        String clientNewDecId = JsonPath.read(clientRes.getResponse().getContentAsString(), "$.decisionId");

        // 구 decisionId로 재요청 시 409 DECISION_ALREADY_SUPERSEDED
        mockMvc.perform(post("/api/v1/decisions/{decisionId}/reviews", clientDecId)
                        .header(HttpHeaders.AUTHORIZATION, hrToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"action":"APPROVE","standardId":"%s"}
                                """.formatted(clientId)))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("DECISION_ALREADY_SUPERSEDED"));

        // 5) DOMAIN 공식 관계 승인 (개별 승인 시 소속 cluster도 자동 CONFIRMED 전환)
        MvcResult domainRes = mockMvc.perform(post("/api/v1/decisions/{decisionId}/reviews", domainDecId)
                        .header(HttpHeaders.AUTHORIZATION, hrToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "action": "APPROVE",
                                  "standardId": "%s",
                                  "approveOfficialRelation": true,
                                  "approvedProjectId": "%s"
                                }
                                """.formatted(domainId, projectId)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.officialRelationApproved").value(true))
                .andReturn();
        String domainNewDecId = JsonPath.read(domainRes.getResponse().getContentAsString(), "$.decisionId");

        assertThat(jdbcTemplate.queryForObject(
                "SELECT status FROM review_cluster WHERE id = ?", String.class, domainClusterId))
                .isEqualTo("CONFIRMED");

        // 6) SKILL 공식 관계 승인 + ROLE 승인 -> fileV1 COMPLETED 전환
        MvcResult skillRes = mockMvc.perform(post("/api/v1/decisions/{decisionId}/reviews", skillDecId)
                        .header(HttpHeaders.AUTHORIZATION, hrToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "action": "APPROVE",
                                  "standardId": "%s",
                                  "approveOfficialRelation": true,
                                  "approvedProjectId": "%s"
                                }
                                """.formatted(skillId, projectId)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.officialRelationApproved").value(true))
                .andReturn();
        String skillNewDecId = JsonPath.read(skillRes.getResponse().getContentAsString(), "$.decisionId");

        mockMvc.perform(post("/api/v1/decisions/{decisionId}/reviews", roleDecId)
                        .header(HttpHeaders.AUTHORIZATION, hrToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"action":"APPROVE","standardId":"%s"}
                                """.formatted(roleId)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.fileCompleted").value(true));

        // project_client / project_domain / project_skill 활성 확인
        assertThat(jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM project_client WHERE project_id = ? AND client_id = ? AND decision_id = ? AND is_active = TRUE",
                Integer.class, projectId, clientId, clientNewDecId)).isEqualTo(1);
        assertThat(jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM project_domain WHERE project_id = ? AND domain_id = ? AND decision_id = ? AND is_active = TRUE",
                Integer.class, projectId, domainId, domainNewDecId)).isEqualTo(1);
        assertThat(jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM project_skill WHERE project_id = ? AND skill_id = ? AND decision_id = ? AND is_active = TRUE",
                Integer.class, projectId, skillId, skillNewDecId)).isEqualTo(1);

        // 7) DOMAIN 판정 WITHDRAW (REVERT 별칭):
        //    -> REVIEW_REQUIRED 복귀 + 별칭 비활성화 + project_domain 비활성화 + 묶음 PENDING 재오픈
        //    -> COMPLETED 파일 REVIEW_REQUIRED 복귀 + 파일 투영 사실 비활성화
        MvcResult withdrawRes = mockMvc.perform(post("/api/v1/decisions/{decisionId}/reviews", domainNewDecId)
                        .header(HttpHeaders.AUTHORIZATION, hrToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"action":"REVERT","reason":"도메인 재검토 필요"}
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("REVIEW_REQUIRED"))
                .andExpect(jsonPath("$.previousDecisionId").value(domainNewDecId))
                .andReturn();
        String domainRevertedId = JsonPath.read(withdrawRes.getResponse().getContentAsString(), "$.decisionId");

        assertThat(jdbcTemplate.queryForObject(
                "SELECT is_active FROM project_domain WHERE decision_id = ?", Boolean.class, domainNewDecId))
                .isFalse();
        assertThat(jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM entity_alias WHERE decision_id = ? AND is_active = TRUE",
                Integer.class, domainNewDecId)).isEqualTo(0);
        assertThat(jdbcTemplate.queryForObject(
                "SELECT status FROM review_cluster WHERE id = ?", String.class, domainClusterId))
                .isEqualTo("PENDING");
        assertThat(jdbcTemplate.queryForObject(
                "SELECT status FROM profile_file WHERE id = ?", String.class, fileV1))
                .isEqualTo("REVIEW_REQUIRED");
        assertThat(jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM participation WHERE source_file_id = ? AND is_active = TRUE",
                Integer.class, fileV1)).isEqualTo(0);

        // 8) 판정 변경 이력 조회 (최초 AI -> HR_CONFIRMED -> WITHDRAW REVIEW_REQUIRED 3건 체인)
        mockMvc.perform(get("/api/v1/decisions/{decisionId}/history", domainRevertedId)
                        .header(HttpHeaders.AUTHORIZATION, hrToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.decisionId").value(domainRevertedId))
                .andExpect(jsonPath("$.items.length()").value(3))
                .andExpect(jsonPath("$.items[0].decisionId").value(domainRevertedId))
                .andExpect(jsonPath("$.items[0].status").value("REVIEW_REQUIRED"))
                .andExpect(jsonPath("$.items[0].previousDecisionId").value(domainNewDecId))
                .andExpect(jsonPath("$.items[0].isLatest").value(true))
                .andExpect(jsonPath("$.items[1].decisionId").value(domainNewDecId))
                .andExpect(jsonPath("$.items[1].status").value("HR_CONFIRMED"))
                .andExpect(jsonPath("$.items[2].decisionId").value(domainDecId));

        // 9) 다시 DOMAIN 확정 후 신규 버전 파일(v2) 완료 시:
        //    v1의 개인 참여 사실은 비활성화되지만 v1에서 승인된 공식 project_client/project_skill은 보존된다!
        mockMvc.perform(post("/api/v1/decisions/{decisionId}/reviews", domainRevertedId)
                        .header(HttpHeaders.AUTHORIZATION, hrToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"action":"APPROVE","standardId":"%s"}
                                """.formatted(domainId)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.fileCompleted").value(true));

        String fileV2 = seedProfileFile(emp, 2, "REVIEW_REQUIRED");
        String jobV2 = seedProcessingJob(fileV2);
        String rowV2 = seedSourceRow(fileV2, emp, 10, "project", "수행이력",
                "{\"period\":\"2025.01 ~ 현재\"}");
        String v2ProjDec = seedDecision(jobV2, rowV2, null, "m-v2p-" + suffix, "project", 0,
                "금융차세대", "PROJECT", null, "REVIEW_REQUIRED", "LOW_CONFIDENCE", "0.7500", "[]", null);

        mockMvc.perform(post("/api/v1/decisions/{decisionId}/reviews", v2ProjDec)
                        .header(HttpHeaders.AUTHORIZATION, hrToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"action":"APPROVE","standardId":"%s"}
                                """.formatted(projectId)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.fileCompleted").value(true));

        // v1 파일은 비활성, v2 파일은 활성
        assertThat(jdbcTemplate.queryForObject(
                "SELECT is_active FROM profile_file WHERE id = ?", Boolean.class, fileV1)).isFalse();
        assertThat(jdbcTemplate.queryForObject(
                "SELECT is_active FROM profile_file WHERE id = ?", Boolean.class, fileV2)).isTrue();
        assertThat(jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM participation WHERE source_file_id = ? AND is_active = TRUE",
                Integer.class, fileV1)).isEqualTo(0);
        assertThat(jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM participation WHERE source_file_id = ? AND is_active = TRUE",
                Integer.class, fileV2)).isEqualTo(1);
        // v1에서 HR 승인한 공식 관계(project_client, project_skill)는 재업로드 후에도 그대로 활성 보존!
        assertThat(jdbcTemplate.queryForObject(
                "SELECT is_active FROM project_client WHERE decision_id = ?", Boolean.class, clientNewDecId))
                .isTrue();
        assertThat(jdbcTemplate.queryForObject(
                "SELECT is_active FROM project_skill WHERE decision_id = ?", Boolean.class, skillNewDecId))
                .isTrue();
    }

    @Test
    void 검토대기_0건_자동확정_파일도_확정경력투영과_56훅이_자동_실행된다() throws Exception {
        String suffix = uniqueTag();
        String empId = seedEmployee("자동확정-" + suffix);
        String projectId = seedProject("자동확정프로젝트-" + suffix);
        String skillId = seedSkill("Kotlin-" + suffix);

        String fileId = "pf-auto-" + UUID.randomUUID();
        String storagePath = profileFileStorage.save(
                empId, fileId, ("# 자동확정 " + suffix).getBytes(StandardCharsets.UTF_8));
        long uploaderId = userRepository.insert(
                "uploader-auto-" + suffix + "@sk.com", "hash", "업로더", Role.HR, null).id();
        String sha256 = (UUID.randomUUID().toString() + UUID.randomUUID()).replace("-", "");
        jdbcTemplate.update("""
                INSERT INTO profile_file (
                    id, employee_id, input_kind, file_name, storage_path,
                    sha256, version, status, is_active, uploaded_by
                )
                VALUES (?, ?, 'MARKDOWN', 'profile.md', ?, ?, 1, 'QUEUED', FALSE, ?)
                """, fileId, empId, storagePath, sha256, uploaderId);

        String jobId = "job-auto-" + UUID.randomUUID();
        jdbcTemplate.update("""
                INSERT INTO processing_job (id, file_id, attempt, status, graph_sync_status, deadline_at)
                VALUES (?, ?, 1, 'QUEUED', 'NOT_REQUESTED', NOW() + INTERVAL '15 minutes')
                """, jobId, fileId);

        String aiResponseJson = """
                {
                  "fileId": "%1$s",
                  "memberId": "%2$s",
                  "standardVersion": "v1",
                  "preprocessed": {
                    "sourceRows": [
                      {
                        "rowId": "%1$s:1",
                        "line": 1,
                        "section": "profile_career",
                        "cells": {"total_years": "6.5", "tenure_years": "2.5"}
                      },
                      {
                        "rowId": "%1$s:10",
                        "line": 10,
                        "section": "project",
                        "subsection": "수행이력",
                        "cells": {"period": "2024.01 ~ 2024.12", "achievement": "자동확정 검증"}
                      }
                    ],
                    "mentions": []
                  },
                  "normalized": {
                    "summary": {"AUTO": 2, "HR": 0, "EXCLUDED": 0},
                    "mentions": [
                      {
                        "mentionId": "%1$s:10:project:0",
                        "rowId": "%1$s:10",
                        "type": "PROJECT",
                        "sourceField": "project",
                        "fragmentIndex": 0,
                        "raw": "자동확정프로젝트",
                        "status": "AUTO",
                        "standardId": "%3$s",
                        "standardName": "자동확정프로젝트-%5$s",
                        "suggestions": [],
                        "confidence": 0.99,
                        "by": "rule",
                        "modelVersion": "test-1.0"
                      },
                      {
                        "mentionId": "%1$s:10:skill:0",
                        "rowId": "%1$s:10",
                        "type": "SKILL",
                        "sourceField": "skill",
                        "fragmentIndex": 0,
                        "raw": "Kotlin",
                        "status": "AUTO",
                        "standardId": "%4$s",
                        "standardName": "Kotlin-%5$s",
                        "suggestions": [],
                        "confidence": 0.98,
                        "by": "alias",
                        "modelVersion": "test-1.0"
                      }
                    ]
                  }
                }
                """.formatted(fileId, empId, projectId, skillId, suffix);

        AiNormalizeResponse parsed = objectMapper.readValue(aiResponseJson, AiNormalizeResponse.class);
        AiNormalizeClient stubAiClient = req -> new AiNormalizeResult(parsed, "0".repeat(64));
        AiNormalizeProperties props = new AiNormalizeProperties(
                "mock", Duration.ofSeconds(2), Duration.ofSeconds(5),
                0, Duration.ofMillis(10), 1, 4, "auto", Duration.ZERO
        );
        ProfileNormalizationService svc = new ProfileNormalizationService(
                profileFileRepository,
                profileFileStorage,
                stubAiClient,
                props,
                transactionTemplate,
                resultHandlerProvider,
                autoCompletionHandlerProvider
        );

        try {
            svc.enqueue(fileId, jobId);

            long deadline = System.currentTimeMillis() + 5_000L;
            while (System.currentTimeMillis() < deadline && HOOK_EVENTS.isEmpty()) {
                Thread.sleep(25L);
            }

            assertThat(jdbcTemplate.queryForObject(
                    "SELECT status FROM profile_file WHERE id = ?", String.class, fileId))
                    .isEqualTo("COMPLETED");
            assertThat(jdbcTemplate.queryForObject(
                    "SELECT is_active FROM profile_file WHERE id = ?", Boolean.class, fileId))
                    .isTrue();
            assertThat(jdbcTemplate.queryForObject(
                    "SELECT graph_sync_status FROM processing_job WHERE id = ?", String.class, jobId))
                    .isEqualTo("PENDING");
            assertThat(jdbcTemplate.queryForObject(
                    "SELECT total_years FROM profile_career WHERE employee_id = ?", Double.class, empId))
                    .isEqualTo(6.5);
            assertThat(jdbcTemplate.queryForObject(
                    "SELECT COUNT(*) FROM participation WHERE employee_id = ? AND project_id = ? AND is_active = TRUE",
                    Integer.class, empId, projectId)).isEqualTo(1);
            assertThat(jdbcTemplate.queryForObject("""
                    SELECT COUNT(*)
                    FROM participation_skill ps
                    JOIN participation p ON p.id = ps.participation_id
                    WHERE p.employee_id = ? AND ps.skill_id = ?
                    """, Integer.class, empId, skillId)).isEqualTo(1);
            assertThat(HOOK_EVENTS).hasSize(1);
            assertThat(HOOK_EVENTS.get(0).fileId()).isEqualTo(fileId);
            assertThat(HOOK_EVENTS.get(0).employeeId()).isEqualTo(empId);
        } finally {
            svc.shutdown();
        }
    }

    @Test
    void 묶음_2번째_판정_철회시_묶음별칭과_profile_career가_정리되고_혼합종결시_대표표준ID와_잘못된action_코드가_유지된다() throws Exception {
        String hrToken = bearerFor(Role.HR, null);
        String suffix = uniqueTag();

        String skillId = seedSkill("GraphQL-" + suffix);
        String emp1 = seedEmployee("철회일-" + suffix);
        String emp2 = seedEmployee("철회이-" + suffix);
        String file1 = seedProfileFile(emp1, 1, "REVIEW_REQUIRED");
        String job1 = seedProcessingJob(file1);
        String file2 = seedProfileFile(emp2, 1, "REVIEW_REQUIRED");
        String job2 = seedProcessingJob(file2);

        seedSourceRow(file1, emp1, 1, "profile_career", null,
                "{\"total_years\":\"7.0\",\"tenure_years\":\"2.0\"}");
        String row1 = seedSourceRow(file1, emp1, 10, "project", null, "{}");
        seedSourceRow(file2, emp2, 1, "profile_career", null,
                "{\"total_years\":\"4.0\",\"tenure_years\":\"1.0\"}");
        String row2 = seedSourceRow(file2, emp2, 10, "project", null, "{}");

        String clusterKey = "gql" + suffix.toLowerCase();
        String clusterId = seedCluster("SKILL", clusterKey, "GQL-" + suffix, 2, 2);
        String dec1 = seedDecision(job1, row1, clusterId, "m-gql1-" + suffix, "skill", 0,
                "GQL-" + suffix, "SKILL", null, "REVIEW_REQUIRED", "LOW_CONFIDENCE", "0.7000", "[]", null);
        String dec2 = seedDecision(job2, row2, clusterId, "m-gql2-" + suffix, "skill", 0,
                "gql-" + suffix, "SKILL", null, "REVIEW_REQUIRED", "LOW_CONFIDENCE", "0.7000", "[]", null);

        // 1) 잘못된 action 요청 시 400 + INVALID_REVIEW_ACTION 유지 검증
        mockMvc.perform(post("/api/v1/review-clusters/{clusterId}/resolve", clusterId)
                        .header(HttpHeaders.AUTHORIZATION, hrToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"action\":\"BOGUS_ACTION\",\"expectedVersion\":1}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_REVIEW_ACTION"));

        mockMvc.perform(post("/api/v1/decisions/{decisionId}/reviews", dec1)
                        .header(HttpHeaders.AUTHORIZATION, hrToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"action\":\"BOGUS_ACTION\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_REVIEW_ACTION"));

        // 2) 묶음 일괄 APPROVE -> 두 파일 모두 COMPLETED + profile_career 생성 + 묶음 별칭 1건 생성
        MvcResult resolveRes = mockMvc.perform(post("/api/v1/review-clusters/{clusterId}/resolve", clusterId)
                        .header(HttpHeaders.AUTHORIZATION, hrToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"action":"APPROVE","standardId":"%s","expectedVersion":1}
                                """.formatted(skillId)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.completedFileIds.length()").value(2))
                .andReturn();
        String aliasId = JsonPath.read(resolveRes.getResponse().getContentAsString(), "$.aliasId");

        // 묶음의 2번째 판정(별칭의 decision_id와 다른 판정)의 최신 ID 조회
        String aliasDecisionId = jdbcTemplate.queryForObject(
                "SELECT decision_id FROM entity_alias WHERE id = ?", String.class, aliasId);
        String secondLatestDecisionId = jdbcTemplate.queryForObject("""
                SELECT id
                FROM decision_log
                WHERE review_cluster_id = ?
                  AND is_latest = TRUE
                  AND id <> ?
                LIMIT 1
                """, String.class, clusterId, aliasDecisionId);
        String secondFileId = jdbcTemplate.queryForObject("""
                SELECT sr.file_id
                FROM decision_log dl
                JOIN source_row sr ON sr.id = dl.source_row_id
                WHERE dl.id = ?
                """, String.class, secondLatestDecisionId);

        assertThat(jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM profile_career WHERE source_file_id = ?", Integer.class, secondFileId))
                .isEqualTo(1);

        // 3) 2번째 판정을 WITHDRAW -> 묶음 별칭(cluster_id) 비활성화 + catalogVersion 갱신 + profile_career 삭제
        mockMvc.perform(post("/api/v1/decisions/{decisionId}/reviews", secondLatestDecisionId)
                        .header(HttpHeaders.AUTHORIZATION, hrToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"action\":\"WITHDRAW\",\"reason\":\"묶음 2번째 건 재검토\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("REVIEW_REQUIRED"))
                .andExpect(jsonPath("$.catalogVersion").isNotEmpty());

        assertThat(jdbcTemplate.queryForObject(
                "SELECT is_active FROM entity_alias WHERE id = ?", Boolean.class, aliasId))
                .isFalse();
        assertThat(jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM profile_career WHERE source_file_id = ?", Integer.class, secondFileId))
                .isEqualTo(0);
        assertThat(jdbcTemplate.queryForObject(
                "SELECT status FROM review_cluster WHERE id = ?", String.class, clusterId))
                .isEqualTo("PENDING");

        // 4) 다시 열린 묶음에서 해당 1건만 EXCLUDE(나머지 1건은 HR_CONFIRMED 상태)
        //    -> 묶음 상태는 CONFIRMED, resolved_standard_id는 NULL이 아닌 skillId 유지!
        String reopenedDecisionId = jdbcTemplate.queryForObject("""
                SELECT id
                FROM decision_log
                WHERE review_cluster_id = ?
                  AND is_latest = TRUE
                  AND status = 'REVIEW_REQUIRED'
                LIMIT 1
                """, String.class, clusterId);

        mockMvc.perform(post("/api/v1/decisions/{decisionId}/reviews", reopenedDecisionId)
                        .header(HttpHeaders.AUTHORIZATION, hrToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"action\":\"EXCLUDE\",\"reason\":\"해당 건만 대상 제외\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("EXCLUDED"));

        Map<String, Object> clusterAfterMixed = jdbcTemplate.queryForMap(
                "SELECT status, resolved_standard_id FROM review_cluster WHERE id = ?", clusterId);
        assertThat(clusterAfterMixed.get("status")).isEqualTo("CONFIRMED");
        assertThat(clusterAfterMixed.get("resolved_standard_id")).isEqualTo(skillId);
        assertThat(dec1).isNotBlank();
        assertThat(dec2).isNotBlank();
    }

    // =========================================================
    // 시드 헬퍼
    // =========================================================

    private String bearerFor(Role role, String employeeId) {
        String email = role.name().toLowerCase() + "-p65-" + UUID.randomUUID().toString().substring(0, 8) + "@sk.com";
        User saved = userRepository.insert(email, "hash", "HR담당자-" + role.name(), role, employeeId);
        return "Bearer " + accessTokenIssuer.issue(saved);
    }

    private static String uniqueTag() {
        return UUID.randomUUID().toString().replace("-", "").substring(0, 6);
    }

    private static String numId(String prefix) {
        return prefix + String.format("%05d", 70000 + SEQ.incrementAndGet());
    }

    private String seedEmployee(String name) {
        String id = "EMP_P65_" + uniqueTag();
        jdbcTemplate.update("INSERT INTO employee (id, display_name) VALUES (?, ?)", id, name);
        return id;
    }

    private String seedProfileFile(String employeeId, int version, String status) {
        String id = "pf-" + UUID.randomUUID();
        long uploaderId = userRepository.insert(
                "uploader-p65-" + uniqueTag() + "@sk.com", "hash", "업로더", Role.HR, null).id();
        String sha256 = (UUID.randomUUID().toString() + UUID.randomUUID()).replace("-", "");
        jdbcTemplate.update("""
                INSERT INTO profile_file (
                    id, employee_id, input_kind, file_name, storage_path,
                    sha256, version, status, is_active, uploaded_by
                )
                VALUES (?, ?, 'MARKDOWN', 'profile.md', '/tmp/test.md', ?, ?, ?, FALSE, ?)
                """, id, employeeId, sha256, version, status, uploaderId);
        return id;
    }

    private String seedProcessingJob(String fileId) {
        String id = "job-" + UUID.randomUUID();
        jdbcTemplate.update("""
                INSERT INTO processing_job (id, file_id, attempt, status, graph_sync_status, deadline_at)
                VALUES (?, ?, 1, 'SUCCEEDED', 'NOT_REQUESTED', NOW() + INTERVAL '15 minutes')
                """, id, fileId);
        return id;
    }

    private String seedSourceRow(
            String fileId,
            String employeeId,
            int line,
            String section,
            String subsection,
            String cellsJson
    ) {
        String id = "sr-" + UUID.randomUUID();
        jdbcTemplate.update("""
                INSERT INTO source_row (id, file_id, employee_id, section, subsection, line, cells)
                VALUES (?, ?, ?, ?, ?, ?, ?::jsonb)
                """, id, fileId, employeeId, section, subsection, line, cellsJson);
        return id;
    }

    private String seedCluster(
            String entityType,
            String clusterKey,
            String representativeText,
            int mentionCount,
            int employeeCount
    ) {
        String id = "rc-" + UUID.randomUUID();
        jdbcTemplate.update("""
                INSERT INTO review_cluster (
                    id, entity_type, cluster_key, representative_text,
                    mention_count, employee_count, status, version
                )
                VALUES (?, ?, ?, ?, ?, ?, 'PENDING', 1)
                """, id, entityType, clusterKey, representativeText, mentionCount, employeeCount);
        return id;
    }

    private String seedDecision(
            String jobId,
            String sourceRowId,
            String clusterId,
            String mentionId,
            String sourceField,
            Integer fragmentIndex,
            String rawText,
            String entityType,
            String standardId,
            String status,
            String hrReason,
            String confidence,
            String candidatesJson,
            String mentionPayloadJson
    ) {
        String id = "dec-" + UUID.randomUUID();
        jdbcTemplate.update("""
                INSERT INTO decision_log (
                    id, job_id, source_row_id, review_cluster_id,
                    mention_id, source_field, fragment_index, raw_text,
                    entity_type, standard_id, status, hr_reason, method,
                    confidence, initial_model_decision, model_version,
                    candidate_ids, mention_payload, is_latest
                )
                VALUES (
                    ?, ?, ?, ?,
                    ?, ?, ?, ?,
                    ?, ?, ?, ?, 'JEV',
                    ?::numeric, ?, 'test-1.0',
                    ?::jsonb, ?::jsonb, TRUE
                )
                """,
                id, jobId, sourceRowId, clusterId,
                mentionId, sourceField, fragmentIndex, rawText,
                entityType, standardId, status, hrReason,
                confidence, status,
                candidatesJson, mentionPayloadJson
        );
        return id;
    }

    private String seedSkill(String name) {
        String id = numId("S");
        jdbcTemplate.update("INSERT INTO skill (id, name, kind) VALUES (?, ?, 'Language')", id, name);
        return id;
    }

    private String seedRole(String name) {
        String id = numId("R");
        jdbcTemplate.update("INSERT INTO role (id, name) VALUES (?, ?)", id, name);
        return id;
    }

    private String seedProject(String name) {
        String id = numId("P");
        jdbcTemplate.update("""
                INSERT INTO project (id, name, business_type, project_year, contract_start_month, is_internal)
                VALUES (?, ?, '구축', 2024, '2024-01', FALSE)
                """, id, name);
        return id;
    }

    private String seedClient(String name) {
        String id = numId("C");
        jdbcTemplate.update("INSERT INTO client (id, name) VALUES (?, ?)", id, name);
        return id;
    }

    private String seedDomain(String name) {
        String id = numId("D");
        jdbcTemplate.update("INSERT INTO domain (id, name) VALUES (?, ?)", id, name);
        return id;
    }

    private String seedJob(String name) {
        String id = numId("J");
        jdbcTemplate.update("INSERT INTO job (id, name) VALUES (?, ?)", id, name);
        return id;
    }

    /** 직무등급은 G1~G5 고정 표준이라 새로 만들지 않고 기존 값을 쓴다. */
    private String seedJobGrade(String name) {
        return "G3";
    }

    private String seedSkillset(String jobId, String name) {
        String id = numId("SS");
        jdbcTemplate.update("INSERT INTO skillset (id, job_id, name) VALUES (?, ?, ?)", id, jobId, name);
        return id;
    }

    private String seedMemberSkill(String category, String skillName) {
        String techCategoryId = numId("TC");
        jdbcTemplate.update("INSERT INTO tech_category (id, category) VALUES (?, ?)", techCategoryId, category);
        String id = numId("MS");
        jdbcTemplate.update("""
                INSERT INTO member_skill_catalog (id, skill_name, tech_category_id)
                VALUES (?, ?, ?)
                """, id, skillName, techCategoryId);
        return id;
    }

    private String seedCertification(String name) {
        String id = numId("CE");
        jdbcTemplate.update("""
                INSERT INTO certification_master (id, name, cert_type, issuer)
                VALUES (?, ?, '국가인증', '테스트기관')
                """, id, name);
        return id;
    }
}
