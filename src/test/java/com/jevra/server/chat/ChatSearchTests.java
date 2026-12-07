package com.jevra.server.chat;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.nullValue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import com.jevra.server.Neo4jTestcontainersConfiguration;
import com.jevra.server.TestcontainersConfiguration;
import com.jevra.server.auth.AccessTokenIssuer;
import com.jevra.server.graph.CareerGraph;
import com.jevra.server.graph.CareerGraph.Client;
import com.jevra.server.graph.CareerGraph.Employee;
import com.jevra.server.graph.CareerGraph.FactSource;
import com.jevra.server.graph.CareerGraph.Participation;
import com.jevra.server.graph.CareerGraph.Project;
import com.jevra.server.graph.CareerGraph.SkillsetLevel;
import com.jevra.server.graph.GraphSyncService;
import com.jevra.server.user.Role;
import com.jevra.server.user.User;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.data.neo4j.core.Neo4jClient;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

/** AI가 해석한 조건으로 실제 Neo4j를 조회하고 랭킹까지 이어지는지 확인한다. */
@SpringBootTest
@AutoConfigureMockMvc
@Import({TestcontainersConfiguration.class, Neo4jTestcontainersConfiguration.class})
class ChatSearchTests {
    private static final FakeAiServer AI = new FakeAiServer();
    private static final String SEARCH = """
            {"type": "query", "intent": "employee_search", "filters": {"skillIds": ["S001"]}, "target": {},
             "resolved": [{"text": "자바", "field": "skillIds", "standardIds": ["S001"], "status": "linked"}], "limit": 20}""";

    @Autowired
    MockMvc mockMvc;

    @Autowired
    AccessTokenIssuer tokens;

    @Autowired
    GraphSyncService sync;

    @Autowired
    Neo4jClient neo4j;

    @Autowired
    JdbcClient jdbc;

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

    @AfterEach
    void removeTeams() {
        jdbc.sql("DELETE FROM organization_membership WHERE id LIKE 'OM9-%'").update();
        jdbc.sql("DELETE FROM team WHERE id IN ('T901', 'T902')").update();
        jdbc.sql("DELETE FROM employee WHERE id LIKE 'V9%'").update();
    }

    @Test
    void shortTermSupportFindsOnlyTheLeadersAvailableMembers() throws Exception {
        team("T901", "V900", "V900", "V901", "V902", "V903", "V904", "V905");
        team("T902", "V950", "V951");
        // 지난 소속, 취소된 소속은 지금 팀원이 아니다.
        jdbc.sql("UPDATE organization_membership SET is_current = FALSE WHERE id = 'OM9-T901-V903'").update();
        jdbc.sql("UPDATE organization_membership SET is_active = FALSE WHERE id = 'OM9-T901-V904'").update();
        for (String id : List.of("V900", "V901", "V903", "V904", "V905", "V950", "V951")) {
            load(id, id);
        }
        loadBusy("V902");
        AI.body = """
                {"type": "query", "intent": "short_term_support",
                 "filters": {"skillIds": ["S001"], "availability": {"from": "2027-01", "to": "2027-01"}},
                 "target": {}, "resolved": [], "limit": 20}""";
        AI.rankBody = """
                {"ranked": [{"employeeId": "V905", "fitScore": 0.8, "fitLabel": "GOOD"},
                            {"employeeId": "V901", "fitScore": 0.4, "fitLabel": "PARTIAL"}], "method": "jev"}""";

        ask("다음 달 단기 지원 보낼 수 있는 팀원 있어?", Role.TEAM_LEAD, "V900").andExpect(status().isOk())
                .andExpect(jsonPath("$.type", is("answer")))
                .andExpect(jsonPath("$.status", is("OK")))
                // 팀장 본인(V900), 참여 중(V902), 지난·취소된 소속(V903, V904), 다른 팀(V951)은 빠진다.
                .andExpect(jsonPath("$.results[*].employeeId", is(List.of("V905", "V901"))))
                .andExpect(jsonPath("$.results[0].fitLabel", is("GOOD")))
                .andExpect(jsonPath("$.graph.nodes[*].id", is(List.of("EMPLOYEE:V905", "EMPLOYEE:V901"))));
        assertThat(rankSent("$.query.intent")).isEqualTo("short_term_support");
        assertThat(rankSent("$.candidates[*].employeeId")).isEqualTo(List.of("V901", "V905"));
    }

    @Test
    void shortTermSupportTellsOthersThatItIsForTeamLeads() throws Exception {
        team("T901", "V900", "V901");
        load("V901", "V901");
        AI.body = """
                {"type": "query", "intent": "short_term_support", "filters": {}, "target": {}, "limit": 20}""";

        for (Role role : List.of(Role.HR, Role.PM, Role.EMPLOYEE)) {
            ask("단기 지원 보낼 사람", role, "V900").andExpect(status().isOk())
                    .andExpect(jsonPath("$.type", is("answer")))
                    .andExpect(jsonPath("$.status", is("NO_TEAM")))
                    .andExpect(jsonPath("$.message").isNotEmpty())
                    .andExpect(jsonPath("$.query.intent", is("short_term_support")))
                    .andExpect(jsonPath("$.results", hasSize(0)))
                    .andExpect(jsonPath("$.graph.nodes", hasSize(0)));
        }
        // 팀을 맡지 않은 팀장
        ask("단기 지원 보낼 사람", Role.TEAM_LEAD, "V901").andExpect(jsonPath("$.status", is("NO_TEAM")));
        assertThat(AI.lastRankBody).isNull();
    }

    @Test
    void everySearchStaysInTheViewersScope() throws Exception {
        team("T901", "V900", "V901");
        team("T902", "V950", "V951");
        for (String id : List.of("V900", "V901", "V951")) {
            load(id, id);
        }
        AI.body = SEARCH;

        // 단기 지원이 아닌 일반 검색도 팀장은 담당 팀원과 본인만, 직원은 본인만 찾는다.
        // 다른 팀 직원(V951)은 답변·그래프·랭킹 근거 어디에도 나오지 않는다.
        ask("자바 개발자 찾아줘", Role.TEAM_LEAD, "V900").andExpect(status().isOk())
                .andExpect(jsonPath("$.results[*].employeeId", is(List.of("V900", "V901"))))
                .andExpect(jsonPath("$.graph.nodes[*].id", is(List.of("EMPLOYEE:V900", "EMPLOYEE:V901"))));
        assertThat(rankSent("$.candidates[*].employeeId")).isEqualTo(List.of("V900", "V901"));

        AI.lastRankBody = null;
        ask("자바 개발자 찾아줘", Role.EMPLOYEE, "V901")
                .andExpect(jsonPath("$.results[*].employeeId", is(List.of("V901"))));
        // 후보가 한 명이면 랭킹을 요청하지 않으므로 다른 사람이 AI로 보내지지도 않는다.
        assertThat(AI.lastRankBody).isNull();

        ask("자바 개발자 찾아줘", Role.HR, null)
                .andExpect(jsonPath("$.results[*].employeeId", is(List.of("V900", "V901", "V951"))));
    }

    @Test
    void availableStaffAnswersWithAvailableEmployees() throws Exception {
        load("V001", "김개발");
        loadBusy("V002");
        AI.body = """
                {"type": "query", "intent": "available_staff", "filters": {}, "target": {}, "limit": 20}""";

        ask("다음 달 투입 가능한 사람 찾아줘").andExpect(status().isOk())
                .andExpect(jsonPath("$.type", is("answer")))
                .andExpect(jsonPath("$.status", is("OK")))
                .andExpect(jsonPath("$.query.intent", is("available_staff")))
                .andExpect(jsonPath("$.results[*].employeeId", is(List.of("V001"))))
                .andExpect(jsonPath("$.compare").value(nullValue()))
                .andExpect(jsonPath("$.distribution").value(nullValue()))
                .andExpect(jsonPath("$.names").isMap());
    }

    @Test
    void answersWithProjectClientDomainAndStandardNamesDictionary() throws Exception {
        load("V001", "김개발");
        AI.body = SEARCH;

        ask("자바 개발자 찾아줘").andExpect(status().isOk())
                .andExpect(jsonPath("$.type", is("answer")))
                .andExpect(jsonPath("$.status", is("OK")))
                .andExpect(jsonPath("$.results[0].projects[0].name", is("차세대 구축")))
                .andExpect(jsonPath("$.results[0].projects[0].clientIds", is(List.of("C02"))))
                .andExpect(jsonPath("$.results[0].projects[0].domainIds", is(List.of("D01"))))
                .andExpect(jsonPath("$.distribution").value(nullValue()))
                .andExpect(jsonPath("$.names.S001", is("Java")))
                .andExpect(jsonPath("$.names.C02", is("SK텔레콤")))
                .andExpect(jsonPath("$.names.D01", is("통신")))
                .andExpect(jsonPath("$.names.R14", is("데이터 분석가")))
                .andExpect(jsonPath("$.names.J05", is("Software Development")))
                .andExpect(jsonPath("$.names.SS10", is("Software Architect")))
                .andExpect(jsonPath("$.names.P0001", is("SK 개발자 통합 플랫폼 구축")));
    }

    @Test
    void skillDistributionAnswersWithBarsAndStandardNames() throws Exception {
        load("V001", "김개발");
        load("V002", "이백엔드");
        AI.body = """
                {"type": "query", "intent": "skill_distribution", "filters": {}, "target": {}, "limit": 20}""";

        ask("전사 기술 분포 보여줘").andExpect(status().isOk())
                .andExpect(jsonPath("$.type", is("answer")))
                .andExpect(jsonPath("$.status", is("OK")))
                .andExpect(jsonPath("$.query.intent", is("skill_distribution")))
                .andExpect(jsonPath("$.compare").value(nullValue()))
                .andExpect(jsonPath("$.distribution.totalEmployees", is(2)))
                .andExpect(jsonPath("$.distribution.skills[0].id", is("S001")))
                .andExpect(jsonPath("$.distribution.skills[0].name", is("Java")))
                .andExpect(jsonPath("$.distribution.skills[0].count", is(2)))
                .andExpect(jsonPath("$.distribution.clients[0].id", is("C02")))
                .andExpect(jsonPath("$.distribution.clients[0].name", is("SK텔레콤")))
                .andExpect(jsonPath("$.distribution.domains[0].id", is("D01")))
                .andExpect(jsonPath("$.distribution.domains[0].name", is("통신")))
                .andExpect(jsonPath("$.names.S001", is("Java")))
                .andExpect(jsonPath("$.names.C02", is("SK텔레콤")));
    }

    @Test
    void growthCheckAnswersWithTheComparison() throws Exception {
        for (int i = 0; i < 6; i++) {
            String id = "V96" + i;
            var employee = new Employee(id, i == 0 ? "유경은" : id, 10.0, List.of("J05"), List.of("G3"),
                    List.of("SS10"), List.of(new SkillsetLevel("SS10", "J05", 1 + i % 5, 12 * (i + 1), "G3")));
            sync.sync(new CareerGraph(employee, List.of(), List.of()), LocalDate.of(2026, 11, 30));
        }
        AI.body = """
                {"type": "query", "intent": "growth_check", "filters": {}, "target": {"employeeName": "유경은"}, "limit": 20}""";

        ask("유경은 성장 점검").andExpect(status().isOk())
                .andExpect(jsonPath("$.type", is("answer")))
                .andExpect(jsonPath("$.status", is("OK")))
                .andExpect(jsonPath("$.results[*].employeeId", is(List.of("V960"))))
                .andExpect(jsonPath("$.graph.nodes", hasSize(0)))
                .andExpect(jsonPath("$.compare.status", is("OK")))
                .andExpect(jsonPath("$.compare.basis", is("SKILLSET")))
                .andExpect(jsonPath("$.compare.skillset.id", is("SS10")))
                .andExpect(jsonPath("$.compare.target.name", is("유경은")))
                .andExpect(jsonPath("$.compare.holders", hasSize(5)));
    }

    @Test
    void fillsGraphFromAnswerResultsWhenAiOmitsGraph() throws Exception {
        load("V001", "김일");
        load("V002", "이이");

        // AI가 graph를 생략하고 정렬된 employeeId만 주면 BE가 graph(results)로 순서대로 채운다.
        AI.body = """
                {"type": "answer",
                 "status": "OK",
                 "message": "조건에 맞는 2명을 찾았어요.",
                 "results": [{"employeeId": "V002", "name": "이이"}, {"employeeId": "V001", "name": "김일"}],
                 "evidence": [{"employeeId": "V002", "nodes": ["PROJECT:P0001"]}]}""";

        ask("자바 개발자").andExpect(status().isOk())
                .andExpect(jsonPath("$.graph.nodes[*].id", is(List.of("EMPLOYEE:V002", "EMPLOYEE:V001"))))
                .andExpect(jsonPath("$.graph.nodes[0].label", is("이이")))
                .andExpect(jsonPath("$.evidence[0].nodes[0]", is("PROJECT:P0001")));

        // AI가 빈 graph({nodes:[], edges:[]})를 보내도 results로 채운다.
        AI.body = """
                {"type": "answer",
                 "status": "OK",
                 "results": [{"employeeId": "V001"}, {"employeeId": "V002"}],
                 "graph": {"nodes": [], "edges": []}}""";

        ask("자바 개발자").andExpect(status().isOk())
                .andExpect(jsonPath("$.graph.nodes[*].id", is(List.of("EMPLOYEE:V001", "EMPLOYEE:V002"))));

        // compare(성장 점검) 응답은 기존과 같이 빈 그래프를 유지한다.
        AI.body = """
                {"type": "answer",
                 "status": "OK",
                 "results": [{"employeeId": "V001"}],
                 "compare": {"status": "OK"}}""";

        ask("김일 성장 점검").andExpect(status().isOk())
                .andExpect(jsonPath("$.graph.nodes", hasSize(0)))
                .andExpect(jsonPath("$.graph.edges", hasSize(0)));
    }

    private void load(String employeeId, String name) {
        var project = new Project("P0001", "차세대 구축", "구축", 2026, false, List.of("D01"),
                List.of(new Client("C02", "SK텔레콤", "SK그룹")));
        var participation = new Participation(project, employeeId + ":1", List.of("R14"), List.of("S001"),
                LocalDate.of(2026, 1, 1), LocalDate.of(2026, 2, 1), false, null, FactSource.JEV, 0.9);
        var employee = new Employee(employeeId, name, 10.0, List.of("J05", "J02"), List.of("G3"), List.of("SS10"));
        sync.sync(new CareerGraph(employee, List.of(participation), List.of()), LocalDate.of(2026, 11, 30));
    }

    /** 팀과 팀원을 PostgreSQL에 넣는다. 팀장도 자기 팀에 소속될 수 있다. */
    private void team(String teamId, String leaderId, String... memberIds) {
        employee(leaderId);
        jdbc.sql("INSERT INTO team (id, name, leader_employee_id) VALUES (?, ?, ?)")
                .params(teamId, teamId, leaderId).update();
        for (String memberId : memberIds) {
            employee(memberId);
            jdbc.sql("INSERT INTO organization_membership (id, employee_id, team_id, start_date, is_current) "
                            + "VALUES (?, ?, ?, DATE '2025-01-01', TRUE)")
                    .params("OM9-" + teamId + "-" + memberId, memberId, teamId).update();
        }
    }

    private void employee(String employeeId) {
        jdbc.sql("INSERT INTO employee (id, display_name) VALUES (?, ?) ON CONFLICT DO NOTHING")
                .params(employeeId, employeeId).update();
    }

    /** 지금도 프로젝트에 참여 중이라 투입할 수 없는 직원 */
    private void loadBusy(String employeeId) {
        var project = new Project("P0002", "운영", "운영", 2026, false, List.of("D01"), List.of());
        var participation = new Participation(project, employeeId + ":1", List.of("R14"), List.of("S001"),
                LocalDate.of(2026, 6, 1), null, true, null, FactSource.JEV, 0.9);
        var employee = new Employee(employeeId, employeeId, 10.0, List.of("J05"), List.of("G3"), List.of("SS10"));
        sync.sync(new CareerGraph(employee, List.of(participation), List.of()), LocalDate.of(2026, 11, 30));
    }

    private ResultActions ask(String question) throws Exception {
        return ask(question, Role.PM, null);
    }

    private ResultActions ask(String question, Role role, String employeeId) throws Exception {
        String token = tokens.issue(new User(1L, "test@sk.com", null, "테스트", role, employeeId));
        return mockMvc.perform(post("/api/v1/chat").contentType(MediaType.APPLICATION_JSON)
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                .content("{\"conversationId\": \"c-001\", \"question\": \"" + question + "\"}"));
    }

    private static Object rankSent(String path) {
        return JsonPath.read(AI.lastRankBody, path);
    }
}
