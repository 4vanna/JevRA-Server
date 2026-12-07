package com.jevra.server.graph;

import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.nullValue;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jevra.server.Neo4jTestcontainersConfiguration;
import com.jevra.server.TestcontainersConfiguration;
import com.jevra.server.auth.AccessTokenIssuer;
import com.jevra.server.graph.CareerGraph.Client;
import com.jevra.server.graph.CareerGraph.Employee;
import com.jevra.server.graph.CareerGraph.FactSource;
import com.jevra.server.graph.CareerGraph.Participation;
import com.jevra.server.graph.CareerGraph.Project;
import com.jevra.server.graph.CareerGraph.Skill;
import com.jevra.server.graph.CareerGraph.SkillLink;
import com.jevra.server.graph.CareerGraph.SkillOrigin;
import com.jevra.server.graph.CareerGraph.SkillsetLevel;
import com.jevra.server.service.TeamMemberRepository;
import com.jevra.server.user.Role;
import com.jevra.server.user.User;
import jakarta.servlet.Filter;
import java.time.LocalDate;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.data.neo4j.core.Neo4jClient;
import org.springframework.http.HttpHeaders;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;

/**
 * 그래프 개요({@code GET /api/v1/graph/overview})의 EMPLOYEE 산점도 지표·참여 요약과 조회 범위 제한을 실제 Neo4j로 확인한다.
 */
@SpringBootTest
@Import({TestcontainersConfiguration.class, Neo4jTestcontainersConfiguration.class})
class GraphOverviewTests {
    private static final LocalDate LOAD_DATE = LocalDate.of(2026, 11, 30);

    @Autowired
    GraphSyncService sync;

    @Autowired
    Neo4jClient neo4j;

    @Autowired
    WebApplicationContext context;

    @Autowired
    AccessTokenIssuer tokens;

    @Autowired
    @Qualifier("springSecurityFilterChain")
    Filter securityFilter;

    @MockitoBean
    TeamMemberRepository teamMembers;

    MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        neo4j.query("MATCH (n) DETACH DELETE n").run();
        when(teamMembers.currentMembers(anyString())).thenReturn(List.of());
        mockMvc = MockMvcBuilders.webAppContextSetup(context).addFilters(securityFilter).build();
    }

    @Test
    void overviewIncludesScatterMetricsAndParticipationsOnlyForEmployees() throws Exception {
        var emp1 = new Employee(
                "V001", "김개발", 7.5,
                List.of("J05"), List.of("G3"), List.of("SS10", "SS20"),
                List.of(
                        new SkillsetLevel("SS10", "J05", 3, 50, "G3"),
                        new SkillsetLevel("SS20", "J05", 5, null, "G3")));
        var part1 = new Participation(
                new Project("P1001", "결제 고도화", "SI", 2025, false, List.of("D01"),
                        List.of(new Client("C02", "SK텔레콤", "통신"))),
                "r1",
                List.of("R01"), List.of("S001", "S009"),
                LocalDate.of(2025, 1, 1), LocalDate.of(2025, 12, 31), false, 12,
                FactSource.JEV, null);
        var skills1 = List.of(
                new SkillLink(new Skill("S001", "Java", "언어"), SkillOrigin.PROJECT, List.of("r1"),
                        FactSource.JEV, null, null),
                new SkillLink(new Skill("MS001", "Java", "언어"), SkillOrigin.PROFILE, List.of("m1"),
                        FactSource.JEV, null, 3),
                new SkillLink(new Skill("MS002", "Spring", "프레임워크"), SkillOrigin.PROFILE, List.of("m2"),
                        FactSource.JEV, null, 2));
        sync.sync(new CareerGraph(emp1, List.of(part1), skills1), LOAD_DATE);

        mockMvc.perform(get("/api/v1/graph/overview").header(HttpHeaders.AUTHORIZATION, bearer(Role.HR, "HR01")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.countsByType.EMPLOYEE", is(1)))
                .andExpect(jsonPath("$.nodes[0].id", is("EMPLOYEE:V001")))
                .andExpect(jsonPath("$.nodes[0].m.level", is(3)))
                .andExpect(jsonPath("$.nodes[0].m.years", is(4.2)))
                .andExpect(jsonPath("$.nodes[0].m.skill", is(2.5)))
                .andExpect(jsonPath("$.nodes[0].m.career", is(7.5)))
                .andExpect(jsonPath("$.nodes[0].ssIds", contains("SS10", "SS20")))
                .andExpect(jsonPath("$.nodes[0].ssLevels", contains(3, 5)))
                .andExpect(jsonPath("$.nodes[0].ssYears[0]", is(4.2)))
                .andExpect(jsonPath("$.nodes[0].ssYears[1]", nullValue()))
                .andExpect(jsonPath("$.nodes[0].pfIds", contains("MS001", "MS002")))
                .andExpect(jsonPath("$.nodes[0].pfLevels", contains(3, 2)))
                .andExpect(jsonPath("$.nodes[0].parts", hasSize(1)))
                .andExpect(jsonPath("$.nodes[0].parts[0].p", is("P1001")))
                .andExpect(jsonPath("$.nodes[0].parts[0].skillIds", contains("S001", "S009")))
                .andExpect(jsonPath("$.nodes[0].parts[0].start", is("2025-01-01")))
                .andExpect(jsonPath("$.nodes[0].parts[0].end", is("2025-12-31")))
                // 직원이 아닌 노드에는 산점도 지표와 참여 목록을 담지 않는다.
                .andExpect(jsonPath("$.nodes[?(@.id == 'PROJECT:P1001')].m").isEmpty())
                .andExpect(jsonPath("$.nodes[?(@.id == 'PROJECT:P1001')].parts").isEmpty())
                .andExpect(jsonPath("$.nodes[?(@.id == 'SKILL:S001')].m").isEmpty())
                .andExpect(jsonPath("$.nodes[?(@.id == 'CLIENT:C02')].m").isEmpty());
    }

    @Test
    void overviewRespectsViewerScopeAndIsolatedOptionWithMetrics() throws Exception {
        when(teamMembers.currentMembers("L1")).thenReturn(List.of("M1"));
        var project = new Project("P1001", "결제", "SI", 2025, false, List.of(), List.of());
        var part = new Participation(project, "r1", List.of("R01"), List.of("S001"),
                LocalDate.of(2025, 1, 1), null, true, null, FactSource.JEV, null);
        sync.sync(new CareerGraph(new Employee("M1", "팀원", 4.0), List.of(part), List.of()), LOAD_DATE);
        sync.sync(new CareerGraph(new Employee("O1", "다른팀", 9.0), List.of(part), List.of()), LOAD_DATE);
        sync.sync(new CareerGraph(new Employee("L1", "팀장", 12.0), List.of(), List.of()), LOAD_DATE);

        // 기본값(includeIsolated=false): 팀장의 팀원 M1만 나오고, 고립된 팀장 L1과 범위 밖 O1은 빠진다.
        mockMvc.perform(get("/api/v1/graph/overview?nodeTypes=EMPLOYEE")
                        .header(HttpHeaders.AUTHORIZATION, bearer(Role.TEAM_LEAD, "L1")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.nodes[*].id", contains("EMPLOYEE:M1")))
                .andExpect(jsonPath("$.nodes[0].m.career", is(4.0)))
                .andExpect(jsonPath("$.nodes[0].m.level", nullValue()))
                .andExpect(jsonPath("$.nodes[0].parts[0].end", nullValue()));

        // includeIsolated=true: 고립된 팀장 L1까지 포함되지만 범위 밖 O1은 여전히 제외된다.
        mockMvc.perform(get("/api/v1/graph/overview?nodeTypes=EMPLOYEE&includeIsolated=true")
                        .header(HttpHeaders.AUTHORIZATION, bearer(Role.TEAM_LEAD, "L1")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.nodes[*].id", contains("EMPLOYEE:M1", "EMPLOYEE:L1")))
                .andExpect(jsonPath("$.countsByType.EMPLOYEE", is(2)));
    }

    @Test
    void overviewReturnsParticipationDatesStoredAsNeo4jDates() throws Exception {
        // 백엔드 적재(GraphSyncService)는 날짜를 문자열로 넣지만, 외부 스크립트가 Neo4j 날짜(date)로 넣어도 같은 모양이어야 한다.
        neo4j.query("""
                CREATE (e:Employee {employeeId: 'V001', name: '김개발', careerYears: 3.0})
                CREATE (p:Project {projectId: 'P1001', name: '결제'})
                CREATE (e)-[:PARTICIPATED_IN {skillIds: ['S001'],
                        startDate: date('2025-01-01'), endDate: date('2025-12-31')}]->(p)""").run();

        mockMvc.perform(get("/api/v1/graph/overview?nodeTypes=EMPLOYEE")
                        .header(HttpHeaders.AUTHORIZATION, bearer(Role.HR, "HR01")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.nodes[0].parts[0].start", is("2025-01-01")))
                .andExpect(jsonPath("$.nodes[0].parts[0].end", is("2025-12-31")));
    }

    private String bearer(Role role, String employeeId) {
        return "Bearer " + tokens.issue(new User(1L, employeeId + "@jevra.test", null, employeeId, role, employeeId));
    }
}
