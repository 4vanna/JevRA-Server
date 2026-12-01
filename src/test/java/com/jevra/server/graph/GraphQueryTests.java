package com.jevra.server.graph;

import static org.hamcrest.Matchers.containsInAnyOrder;
import static org.hamcrest.Matchers.everyItem;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.is;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jevra.server.TestcontainersConfiguration;
import com.jevra.server.graph.CareerGraph.Client;
import com.jevra.server.graph.CareerGraph.Employee;
import com.jevra.server.graph.CareerGraph.FactSource;
import com.jevra.server.graph.CareerGraph.Participation;
import com.jevra.server.graph.CareerGraph.Project;
import com.jevra.server.graph.CareerGraph.Skill;
import com.jevra.server.graph.CareerGraph.SkillLink;
import com.jevra.server.graph.CareerGraph.SkillOrigin;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.data.neo4j.core.Neo4jClient;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;

/** 적재한 데이터가 조회 API에서 올바르게 나오는지 실제 Neo4j로 확인한다. */
@SpringBootTest
@Import({TestcontainersConfiguration.class, GraphSyncServiceTests.Neo4jConfig.class})
class GraphQueryTests {
    private static final LocalDate LOAD_DATE = LocalDate.of(2026, 11, 30);

    @Autowired
    GraphSyncService sync;

    @Autowired
    Neo4jClient neo4j;

    @Autowired
    WebApplicationContext context;

    MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        mockMvc = MockMvcBuilders.webAppContextSetup(context).build();
        neo4j.query("MATCH (n) DETACH DELETE n").run();
    }

    @Test
    void employeeDetailReturnsEverythingAndMergesSameNames() throws Exception {
        var participations = new ArrayList<Participation>();
        var skills = new ArrayList<SkillLink>();
        for (int i = 0; i < 60; i++) {
            participations.add(participation("P" + (1000 + i), "V001:" + i, "2026-01-01", "2026-02-01", false));
            skills.add(skill("S" + (100 + i), "기술" + i, SkillOrigin.PROJECT));
        }
        skills.add(skill("S500", "JavaScript", SkillOrigin.PROJECT));
        skills.add(skill("MS107", "javascript", SkillOrigin.PROFILE));
        skills.add(skill("MS108", "JavaScript", SkillOrigin.PROFILE));
        load("V001", participations, skills);

        search("""
                {"type": "query", "intent": "employee_detail", "target": {"employeeId": "V001"}}""")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.results[0].projects", hasSize(60)))
                .andExpect(jsonPath("$.results[0].skills", hasSize(61)))
                .andExpect(jsonPath("$.results[0].skills[?(@.name =~ /javascript/i)]", hasSize(1)))
                // 보유기술 표(MS###)보다 표준 기술(S###)의 표기를 쓴다.
                .andExpect(jsonPath("$.results[0].skills[?(@.name =~ /javascript/i)].name", is(List.of("JavaScript"))))
                .andExpect(jsonPath("$.results[0].skills[?(@.name =~ /javascript/i)].skillIds[*]",
                        containsInAnyOrder("S500", "MS107", "MS108")))
                .andExpect(jsonPath("$.results[0].skills[?(@.name =~ /javascript/i)].origins[*]",
                        containsInAnyOrder("PROJECT", "PROFILE")))
                .andExpect(jsonPath("$.graph.nodes", hasSize(10)));
    }

    @Test
    void employeeDetailTellsOngoingFromUnknownEnd() throws Exception {
        load("V001", List.of(
                participation("P1001", "V001:1", "2025-01-01", null, true),
                participation("P1002", "V001:2", "2025-01-01", null, false)), List.of());

        search("""
                {"type": "query", "intent": "employee_detail", "target": {"employeeId": "V001"}}""")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.results[0].projects[*].projectId", is(List.of("P1001", "P1002"))))
                .andExpect(jsonPath("$.results[0].projects[*].ongoing", is(List.of(true, false))));
    }

    @Test
    void employeeSearchPutsUnknownCareerLast() throws Exception {
        var participations = List.of(participation("P1001", "a", "2026-01-01", "2026-02-01", false));
        sync.sync(new CareerGraph(new Employee("V001", "V001", null), participations, List.of()), LOAD_DATE);
        sync.sync(new CareerGraph(new Employee("V002", "V002", 3.0), participations, List.of()), LOAD_DATE);
        sync.sync(new CareerGraph(new Employee("V003", "V003", 10.0), participations, List.of()), LOAD_DATE);

        search("""
                {"type": "query", "intent": "employee_search", "filters": {"projectIds": ["P1001"]}}""")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.results[*].employeeId", is(List.of("V003", "V002", "V001"))));
    }

    @Test
    void periodSearchExcludesUnknownDatesAndKeepsOngoing() throws Exception {
        load("V001", participation("P1001", "a", "2026-02-01", "2026-04-30", false));
        load("V002", participation("P1001", "b", null, null, false));
        load("V003", participation("P1001", "c", "2025-01-01", null, true));
        load("V004", participation("P1001", "d", "2025-01-01", "2025-12-31", false));
        load("V005", participation("P1001", "e", "2026-06-01", "2026-12-31", false));
        load("V006", participation("P1001", "f", "2025-01-01", null, false));

        assertPeriod("\"from\": \"2026-03\", \"to\": \"2026-03\"", "V001", "V003");
        assertPeriod("\"from\": \"2026-03\"", "V001", "V003", "V005");
        assertPeriod("\"to\": \"2025-12\"", "V003", "V004", "V006");
        // 종료일을 몰라도 기간 시작 이후에 시작했으면 기간과 겹친다.
        assertPeriod("\"from\": \"2024-06\"", "V001", "V003", "V004", "V005", "V006");
        assertPeriod("\"from\": \"2025-01\", \"to\": \"2025-01\"", "V003", "V004", "V006");
        // 기간을 묻지 않으면 날짜 없는 참여도 찾는다.
        search("""
                {"type": "query", "intent": "employee_search", "filters": {"projectIds": ["P1001"]}}""")
                .andExpect(jsonPath("$.results", hasSize(6)));
    }

    @Test
    void expandsOnlyChosenRelationships() throws Exception {
        load("V001", List.of(participation("P1001", "V001:1", "2026-01-01", "2026-06-30", false)),
                List.of(skill("S100", "Java", SkillOrigin.PROJECT)));
        load("V002", participation("P1001", "V002:1", "2026-01-01", "2026-06-30", false));

        expand("Employee:V001", "types=PARTICIPATED_IN")
                .andExpect(jsonPath("$.connections[*].node.id", is(List.of("Project:P1001"))))
                .andExpect(jsonPath("$.total", is(1)))
                .andExpect(jsonPath("$.hasMore", is(false)));
        expand("Employee:V001", "types=HAS_SKILL")
                .andExpect(jsonPath("$.connections[*].node.id", is(List.of("Skill:S100"))));
        expand("Employee:V001", "types=WORKED_WITH")
                .andExpect(jsonPath("$.connections[*].node.id", is(List.of("Employee:V002"))));
        expand("Project:P1001", "types=PARTICIPATED_IN,FOR_CLIENT")
                .andExpect(jsonPath("$.connections[*].node.id",
                        containsInAnyOrder("Employee:V001", "Employee:V002", "Client:C02")));
        expand("Client:C02", "types=FOR_CLIENT")
                .andExpect(jsonPath("$.connections[*].node.id", is(List.of("Project:P1001"))));
        expand("Skill:S100", "types=FOR_CLIENT")
                .andExpect(jsonPath("$.connections", hasSize(0)))
                .andExpect(jsonPath("$.total", is(0)));
        expand("Employee:V001", "").andExpect(jsonPath("$.total", is(3)));
    }

    @Test
    void readsTheRestWithOffset() throws Exception {
        var participations = new ArrayList<Participation>();
        for (int i = 0; i < 15; i++) {
            participations.add(participation("P" + (1000 + i), "V001:" + i, "2026-01-01", "2026-02-01", false));
        }
        // 같은 프로젝트의 다른 행은 한 번만 센다.
        participations.add(participation("P1000", "V001:99", "2025-01-01", "2025-02-01", false));
        load("V001", participations, List.of());

        expand("Employee:V001", "types=PARTICIPATED_IN")
                .andExpect(jsonPath("$.connections", hasSize(10)))
                .andExpect(jsonPath("$.total", is(15)))
                .andExpect(jsonPath("$.hasMore", is(true)));
        expand("Employee:V001", "types=PARTICIPATED_IN&offset=10")
                .andExpect(jsonPath("$.connections", hasSize(5)))
                .andExpect(jsonPath("$.connections[*].relationshipType", everyItem(is("PARTICIPATED_IN"))))
                .andExpect(jsonPath("$.hasMore", is(false)));
    }

    @Test
    void rejectsInvalidParameters() throws Exception {
        for (String query : List.of("types=DELETE_ALL", "limit=11", "limit=0", "offset=-1")) {
            mockMvc.perform(get("/api/v1/graph/nodes/Employee:V001?" + query)).andExpect(status().isBadRequest());
        }
        mockMvc.perform(get("/api/v1/graph?limit=11")).andExpect(status().isBadRequest());
    }

    @Test
    void loadedDataIsVisibleInBrowse() throws Exception {
        load("V001", participation("P1001", "V001:1", "2026-01-01", "2026-06-30", false));

        mockMvc.perform(get("/api/v1/graph").param("nodeId", "V001"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.nodes[*].id", containsInAnyOrder("Employee:V001", "Project:P1001")));
    }

    private void assertPeriod(String period, String... employeeIds) throws Exception {
        search("""
                {"type": "query", "intent": "employee_search", "filters": {"period": {%s}}}""".formatted(period))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.results[*].employeeId", containsInAnyOrder(employeeIds)));
    }

    private ResultActions search(String body) throws Exception {
        return mockMvc.perform(post("/api/graph/search").contentType(MediaType.APPLICATION_JSON).content(body));
    }

    private ResultActions expand(String nodeId, String query) throws Exception {
        return mockMvc.perform(get("/api/v1/graph/nodes/" + nodeId + "?" + query)).andExpect(status().isOk());
    }

    private void load(String employeeId, Participation participation) {
        load(employeeId, List.of(participation), List.of());
    }

    private void load(String employeeId, List<Participation> participations, List<SkillLink> skills) {
        sync.sync(new CareerGraph(new Employee(employeeId, employeeId, 10.0), participations, skills), LOAD_DATE);
    }

    private static Participation participation(String projectId, String rowId, String start, String end,
                                               boolean ongoing) {
        var project = new Project(projectId, projectId, "운영", 2026, false, List.of("D01"),
                List.of(new Client("C02", "SK텔레콤", "SK그룹")));
        return new Participation(project, rowId, List.of("R14"), List.of(),
                start == null ? null : LocalDate.parse(start), end == null ? null : LocalDate.parse(end),
                ongoing, null, FactSource.JEV, 0.9);
    }

    private static SkillLink skill(String id, String name, SkillOrigin origin) {
        return new SkillLink(new Skill(id, name, null), origin, List.of("V001:1"), FactSource.JEV, 0.9);
    }
}
