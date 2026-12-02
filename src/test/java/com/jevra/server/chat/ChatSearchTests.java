package com.jevra.server.chat;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.nullValue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import com.jevra.server.TestcontainersConfiguration;
import com.jevra.server.auth.AccessTokenIssuer;
import com.jevra.server.graph.CareerGraph;
import com.jevra.server.graph.CareerGraph.Client;
import com.jevra.server.graph.CareerGraph.Employee;
import com.jevra.server.graph.CareerGraph.FactSource;
import com.jevra.server.graph.CareerGraph.Participation;
import com.jevra.server.graph.CareerGraph.Project;
import com.jevra.server.graph.GraphSyncService;
import com.jevra.server.user.Role;
import com.jevra.server.user.User;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.data.neo4j.core.Neo4jClient;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.testcontainers.neo4j.Neo4jContainer;
import org.testcontainers.utility.DockerImageName;

/** AI가 해석한 조건으로 실제 Neo4j를 조회하고 랭킹까지 이어지는지 확인한다. */
@SpringBootTest
@AutoConfigureMockMvc
@Import({TestcontainersConfiguration.class, ChatSearchTests.Neo4jConfig.class})
class ChatSearchTests {
    private static final FakeAiServer AI = new FakeAiServer();
    private static final String SEARCH = """
            {"type": "query", "intent": "employee_search", "filters": {"skillIds": ["S001"]}, "target": {},
             "resolved": [{"text": "자바", "field": "skillIds", "standardIds": ["S001"], "status": "linked"}], "limit": 20}""";

    @TestConfiguration(proxyBeanMethods = false)
    static class Neo4jConfig {
        @Bean
        @ServiceConnection
        Neo4jContainer neo4jContainer() {
            return new Neo4jContainer(DockerImageName.parse("neo4j:5.26.32"));
        }
    }

    @Autowired
    MockMvc mockMvc;

    @Autowired
    AccessTokenIssuer tokens;

    @Autowired
    GraphSyncService sync;

    @Autowired
    Neo4jClient neo4j;

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("ai.server-url", AI::url);
        registry.add("ai.chat.read-timeout", () -> "3s");
    }

    @BeforeEach
    void setUp() {
        AI.reset();
        AI.rankPathSeparated = true;
        neo4j.query("MATCH (n) DETACH DELETE n").run();
    }

    @Test
    void answersInRankedOrderWithReasons() throws Exception {
        load("V001", "V001");
        load("V002", "V002");
        AI.body = SEARCH;
        AI.rankBody = """
                {"ranked": [
                   {"employeeId": "V002", "fitScore": 0.93, "fitLabel": "GOOD",
                    "reasons": [{"field": "skillIds", "standardId": "S001", "name": "Java", "projectIds": ["P0001"]}], "unmet": []},
                   {"employeeId": "V001", "fitScore": 0.2, "fitLabel": "POOR", "reasons": [],
                    "unmet": [{"field": "availability", "reason": "NO_DATA"}]}],
                 "method": "jev"}""";

        ask("자바 개발자 찾아줘").andExpect(status().isOk())
                .andExpect(jsonPath("$.type", is("answer")))
                .andExpect(jsonPath("$.status", is("OK")))
                .andExpect(jsonPath("$.results[*].employeeId", is(List.of("V002", "V001"))))
                .andExpect(jsonPath("$.results[0].fitLabel", is("GOOD")))
                .andExpect(jsonPath("$.results[0].reasons[0].name", is("Java")))
                .andExpect(jsonPath("$.results[1].unmet[0].reason", is("NO_DATA")))
                .andExpect(jsonPath("$.graph.nodes[0].id", is("EMPLOYEE:V002")))
                .andExpect(jsonPath("$.resolved[0].text", is("자바")))
                // 앱이 다음 질문의 history에 담아 보낼 조건
                .andExpect(jsonPath("$.query.intent", is("employee_search")))
                .andExpect(jsonPath("$.query.filters.skillIds", is(List.of("S001"))))
                .andExpect(jsonPath("$.query.limit", is(20)))
                .andExpect(jsonPath("$.query.resolved").doesNotExist());

        assertThat(rankSent("$.question")).isEqualTo("자바 개발자 찾아줘");
        assertThat(rankSent("$.askedAt")).isEqualTo(LocalDate.now(ZoneId.of("Asia/Seoul")).toString());
        assertThat(rankSent("$.query.intent")).isEqualTo("employee_search");
        assertThat(rankSent("$.candidates[*].employeeId")).isEqualTo(List.of("V001", "V002"));
        assertThat(rankSent("$.candidates[0].careerYears")).isEqualTo(10.0);
        assertThat(rankSent("$.candidates[0].availableFrom")).isNull();
        // 직무는 여러 개라 목록으로 보낸다 (JevRA-AI#112)
        assertThat(rankSent("$.candidates[0].jobIds")).isEqualTo(List.of("J02", "J05"));
        assertThat(rankSent("$.candidates[0].skillsetIds")).isEqualTo(List.of("SS10"));
        assertThat(rankSent("$.candidates[0].projects[0].projectId")).isEqualTo("P0001");
        assertThat(rankSent("$.candidates[0].projects[0].skillIds")).isEqualTo(List.of("S001"));
        assertThat(rankSent("$.candidates[0].projects[0].start")).isEqualTo("2026-01");
    }

    @Test
    void keepsTheSearchOrderWhenRankingFails() throws Exception {
        load("V001", "V001");
        load("V002", "V002");
        AI.body = SEARCH;

        ask("자바").andExpect(status().isOk())
                .andExpect(jsonPath("$.results[*].employeeId", is(List.of("V001", "V002"))))
                .andExpect(jsonPath("$.results[0].fitLabel", nullValue()))
                .andExpect(jsonPath("$.results[0].reasons", hasSize(0)));
        assertThat(AI.lastRankBody).isNotNull();
    }

    @Test
    void graphShowsTheBestTen() throws Exception {
        IntStream.rangeClosed(1, 12).forEach(i -> load("V0%02d".formatted(i), "V0%02d".formatted(i)));
        AI.body = SEARCH;
        AI.rankBody = "{\"ranked\": [" + IntStream.rangeClosed(1, 12).mapToObj(i -> 13 - i)
                .map(i -> "{\"employeeId\": \"V0%02d\", \"fitScore\": 0.5, \"fitLabel\": \"PARTIAL\"}".formatted(i))
                .collect(Collectors.joining(",")) + "], \"method\": \"jev\"}";

        ask("자바").andExpect(status().isOk())
                .andExpect(jsonPath("$.results", hasSize(12)))
                .andExpect(jsonPath("$.graph.nodes", hasSize(10)))
                .andExpect(jsonPath("$.graph.nodes[0].id", is("EMPLOYEE:V012")))
                .andExpect(jsonPath("$.graph.nodes[9].id", is("EMPLOYEE:V003")));
    }

    @Test
    void doesNotRankOnePersonOrProjects() throws Exception {
        load("V001", "V001");
        AI.body = SEARCH;
        ask("자바").andExpect(jsonPath("$.results", hasSize(1)));

        AI.body = """
                {"type": "query", "intent": "project_review", "filters": {"projectIds": ["P0001"]}, "target": {}, "limit": 20}""";
        ask("P0001 어땠어?").andExpect(status().isOk())
                .andExpect(jsonPath("$.results[0].projectId", is("P0001")))
                .andExpect(jsonPath("$.results[0].fitLabel").doesNotExist());
        assertThat(AI.lastRankBody).isNull();
    }

    @Test
    void asksWhichEmployeeWhenNamesAreTheSame() throws Exception {
        load("V001", "유경은");
        load("V002", "유경은");
        load("V003", "남연주");
        AI.body = """
                {"type": "query", "intent": "employee_search", "filters": {"skillIds": ["S001"]},
                 "target": {"employeeName": "유경은"}, "resolved": [], "limit": 20}""";

        ask("유경은 자바 해봤어?").andExpect(status().isOk())
                .andExpect(jsonPath("$.type", is("clarify")))
                .andExpect(jsonPath("$.about", is("target")))
                .andExpect(jsonPath("$.options[*].label", is(List.of("유경은 (V001)", "유경은 (V002)", "기타 (직접 입력)"))))
                .andExpect(jsonPath("$.options[1].employeeName", is("V002")))
                .andExpect(jsonPath("$.pending.intent", is("employee_search")))
                .andExpect(jsonPath("$.pending.filters.skillIds", is(List.of("S001"))))
                .andExpect(jsonPath("$.pending.target.employeeName").doesNotExist());
        assertThat(AI.lastRankBody).isNull();

        // 고른 보기는 AI가 target.employeeName에 넣어 돌려준다 (JevRA-AI query.py choose).
        AI.body = """
                {"type": "query", "intent": "employee_search", "filters": {"skillIds": ["S001"]},
                 "target": {"employeeName": "V002"}, "resolved": [], "limit": 20}""";
        ask("유경은 (V002)").andExpect(jsonPath("$.type", is("answer")))
                .andExpect(jsonPath("$.results[*].employeeId", is(List.of("V002"))));
    }

    @Test
    void tellsPlannedPurposesWithTheConditions() throws Exception {
        AI.body = """
                {"type": "query", "intent": "growth_check", "filters": {}, "target": {"employeeName": "유경은"}, "limit": 20}""";

        ask("유경은 성장 점검").andExpect(status().isOk())
                .andExpect(jsonPath("$.type", is("answer")))
                .andExpect(jsonPath("$.status", is("PLANNED")))
                .andExpect(jsonPath("$.message").isNotEmpty())
                .andExpect(jsonPath("$.query.intent", is("growth_check")))
                .andExpect(jsonPath("$.results", hasSize(0)));
    }

    private void load(String employeeId, String name) {
        var project = new Project("P0001", "차세대 구축", "구축", 2026, false, List.of("D01"),
                List.of(new Client("C02", "SK텔레콤", "SK그룹")));
        var participation = new Participation(project, employeeId + ":1", List.of("R14"), List.of("S001"),
                LocalDate.of(2026, 1, 1), LocalDate.of(2026, 2, 1), false, null, FactSource.JEV, 0.9);
        var employee = new Employee(employeeId, name, 10.0, List.of("J05", "J02"), List.of("G3"), List.of("SS10"));
        sync.sync(new CareerGraph(employee, List.of(participation), List.of()), LocalDate.of(2026, 11, 30));
    }

    private ResultActions ask(String question) throws Exception {
        String token = tokens.issue(new User(1L, "test@sk.com", null, "테스트", Role.PM, null));
        return mockMvc.perform(post("/api/v1/chat").contentType(MediaType.APPLICATION_JSON)
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                .content("{\"conversationId\": \"c-001\", \"question\": \"" + question + "\"}"));
    }

    private static Object rankSent(String path) {
        return JsonPath.read(AI.lastRankBody, path);
    }
}
