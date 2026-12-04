package com.jevra.server.graph;

import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.is;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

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
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;

/** 역량 분포 집계(skill_distribution)를 실제 Neo4j·PostgreSQL로 검증한다. */
@SpringBootTest
@Import({TestcontainersConfiguration.class, GraphSyncServiceTests.Neo4jConfig.class})
class SkillDistributionTests {
    private static final LocalDate LOAD_DATE = LocalDate.of(2026, 11, 30);

    @Autowired
    GraphSyncService sync;

    @Autowired
    Neo4jClient neo4j;

    @Autowired
    JdbcClient jdbc;

    @Autowired
    WebApplicationContext context;

    @Autowired
    AccessTokenIssuer tokens;

    @Autowired
    @Qualifier("springSecurityFilterChain")
    Filter securityFilter;

    MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        mockMvc = MockMvcBuilders.webAppContextSetup(context).addFilters(securityFilter).build();
        neo4j.query("MATCH (n) DETACH DELETE n").run();
    }

    @Test
    void aggregatesWholeCompanyDistinctCountsAndResolvesStandardNames() throws Exception {
        // V001: 프로젝트 2건 모두 S001·R14·C02·D01 (직원당 1회만 집계되어야 함) + 프로필 보유기술 MS009
        sync.sync(new CareerGraph(
                new Employee("V001", "김개발", 10.0, List.of("J05"), List.of("G3"), List.of("SS10")),
                List.of(
                        participation("P1001", "V001:1", "C02", "SK텔레콤", "D01", "R14",
                                List.of("S001", "S002"), "2024-01-01", "2024-12-31", false),
                        participation("P1002", "V001:2", "C02", "SK텔레콤", "D01", "R14",
                                List.of("S001"), "2025-01-01", null, true)),
                List.of(new SkillLink(new Skill("MS009", "pytorch-raw", "MS009"), SkillOrigin.PROFILE,
                        List.of("V001:ms"), FactSource.JEV, 0.9))), LOAD_DATE);
        // V002: S001 + R05 + C03 + D02
        sync.sync(new CareerGraph(
                new Employee("V002", "이아키", 8.0, List.of("J05", "J02"), List.of("G3"), List.of("SS10")),
                List.of(participation("P1003", "V002:1", "C03", "SK브로드밴드", "D02", "R05",
                        List.of("S001"), "2024-06-01", "2025-06-30", false)),
                List.of()), LOAD_DATE);

        search(Role.HR, null, """
                {"type": "query", "intent": "skill_distribution", "filters": {}, "target": {}, "limit": 20}""")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status", is("OK")))
                .andExpect(jsonPath("$.graph.nodes", hasSize(0)))
                .andExpect(jsonPath("$.distribution.totalEmployees", is(2)))
                .andExpect(jsonPath("$.distribution.skills[*].id", is(List.of("S001", "MS009", "S002"))))
                .andExpect(jsonPath("$.distribution.skills[0].name", is("Java")))
                .andExpect(jsonPath("$.distribution.skills[0].count", is(2)))
                .andExpect(jsonPath("$.distribution.skills[1].name", is("PyTorch")))
                .andExpect(jsonPath("$.distribution.skills[1].count", is(1)))
                .andExpect(jsonPath("$.distribution.roles[*].id", is(List.of("R05", "R14"))))
                .andExpect(jsonPath("$.distribution.roles[0].name", is("SA")))
                .andExpect(jsonPath("$.distribution.roles[1].name", is("데이터 분석가")))
                .andExpect(jsonPath("$.distribution.domains[*].id", is(List.of("D01", "D02"))))
                .andExpect(jsonPath("$.distribution.clients[*].id", is(List.of("C02", "C03"))))
                .andExpect(jsonPath("$.distribution.clients[0].name", is("SK텔레콤")))
                .andExpect(jsonPath("$.distribution.clients[1].name", is("SK브로드밴드")))
                .andExpect(jsonPath("$.distribution.jobs[0].id", is("J05")))
                .andExpect(jsonPath("$.distribution.jobs[0].name", is("Software Development")))
                .andExpect(jsonPath("$.distribution.jobs[0].count", is(2)))
                .andExpect(jsonPath("$.distribution.skillsets[0].id", is("SS10")))
                .andExpect(jsonPath("$.distribution.skillsets[0].name", is("Software Architect")))
                .andExpect(jsonPath("$.distribution.skillsets[0].count", is(2)));
    }

    @Test
    void mergesSameSkillNameAcrossProjectAndProfileCodesIntoOneBar() throws Exception {
        // 시드에서 Java = S001(프로젝트)·MS132(보유, 백엔드)·MS160(보유, 프론트엔드 웹),
        // Node.js = S084·MS133("node.js")·MS158로 번호가 나뉘어 있다.
        sync.sync(new CareerGraph(
                new Employee("V001", "김개발", 10.0, List.of("J05"), List.of("G3"), List.of("SS10")),
                List.of(participation("P1001", "V001:1", "C02", "SK텔레콤", "D01", "R14",
                        List.of("S001"), "2024-01-01", "2024-12-31", false)),
                List.of()), LOAD_DATE);
        sync.sync(new CareerGraph(
                new Employee("V002", "이백엔드", 8.0, List.of("J05"), List.of("G3"), List.of("SS10")),
                List.of(),
                List.of(profileSkill("MS132", "Java", "V002:ms"), profileSkill("MS133", "node.js", "V002:ms"))),
                LOAD_DATE);
        // V003은 Java를 두 번호(S001·MS160)로, Node.js를 두 번호(S084·MS158)로 가졌어도 각각 1명이다.
        sync.sync(new CareerGraph(
                new Employee("V003", "박프론트", 6.0, List.of("J05"), List.of("G2"), List.of("SS10")),
                List.of(participation("P1002", "V003:1", "C02", "SK텔레콤", "D01", "R14",
                        List.of("S001", "S084"), "2024-01-01", "2024-12-31", false)),
                List.of(profileSkill("MS160", "Java", "V003:ms"), profileSkill("MS158", "Node.js", "V003:ms"))),
                LOAD_DATE);

        search(Role.HR, null, """
                {"type": "query", "intent": "skill_distribution", "filters": {}, "target": {}, "limit": 20}""")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.distribution.totalEmployees", is(3)))
                .andExpect(jsonPath("$.distribution.skills[*].id", is(List.of("S001", "S084"))))
                .andExpect(jsonPath("$.distribution.skills[0].name", is("Java")))
                .andExpect(jsonPath("$.distribution.skills[0].count", is(3)))
                .andExpect(jsonPath("$.distribution.skills[1].name", is("Node.js")))
                .andExpect(jsonPath("$.distribution.skills[1].count", is(2)));
    }

    @Test
    void projectFiltersCountOnlyMatchingParticipationsAndExcludeUnrelatedProfileSkills() throws Exception {
        sync.sync(new CareerGraph(
                new Employee("V001", "김개발", 10.0, List.of("J05"), List.of("G3"), List.of("SS10")),
                List.of(
                        participation("P1001", "V001:1", "C02", "SK텔레콤", "D01", "R14",
                                List.of("S001"), "2023-01-01", "2023-12-31", false),
                        participation("P1002", "V001:2", "C03", "SK브로드밴드", "D02", "R05",
                                List.of("S002"), "2026-01-01", null, true)),
                List.of(new SkillLink(new Skill("MS009", "PyTorch", "MS009"), SkillOrigin.PROFILE,
                        List.of("V001:ms"), FactSource.JEV, 0.9))), LOAD_DATE);

        // 고객사 C02 필터: P1001만 집계되어야 하며 P1002(S002, C03, D02)와 프로필 기술(MS009)은 제외된다.
        search(Role.HR, null, """
                {"type": "query", "intent": "skill_distribution",
                 "filters": {"clientIds": ["C02"], "projectStatus": "ended"}, "target": {}, "limit": 20}""")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status", is("OK")))
                .andExpect(jsonPath("$.distribution.totalEmployees", is(1)))
                .andExpect(jsonPath("$.distribution.skills[*].id", is(List.of("S001"))))
                .andExpect(jsonPath("$.distribution.clients[*].id", is(List.of("C02"))))
                .andExpect(jsonPath("$.distribution.domains[*].id", is(List.of("D01"))))
                .andExpect(jsonPath("$.distribution.roles[*].id", is(List.of("R14"))));
    }

    @Test
    void respectsViewerScopeAndReturnsEmptyOkWhenZeroMatched() throws Exception {
        jdbc.sql("DELETE FROM organization_membership WHERE id LIKE 'OM-DIST-%'").update();
        jdbc.sql("DELETE FROM team WHERE id = 'T990'").update();
        jdbc.sql("INSERT INTO employee (id, display_name) VALUES ('V910', '팀장'), ('V911', '팀원'), ('V912', '타팀') "
                + "ON CONFLICT DO NOTHING").update();
        jdbc.sql("INSERT INTO team (id, name, leader_employee_id) VALUES ('T990', '분포팀', 'V910')").update();
        jdbc.sql("INSERT INTO organization_membership (id, employee_id, team_id, start_date, is_current) "
                + "VALUES ('OM-DIST-1', 'V911', 'T990', DATE '2025-01-01', TRUE)").update();

        sync.sync(new CareerGraph(
                new Employee("V910", "팀장", 12.0, List.of("J02"), List.of("G4"), List.of("SS10")),
                List.of(participation("P1001", "V910:1", "C02", "SK텔레콤", "D01", "R14",
                        List.of("S001"), "2024-01-01", "2024-12-31", false)),
                List.of()), LOAD_DATE);
        sync.sync(new CareerGraph(
                new Employee("V911", "팀원", 5.0, List.of("J05"), List.of("G2"), List.of("SS10")),
                List.of(participation("P1002", "V911:1", "C02", "SK텔레콤", "D01", "R14",
                        List.of("S001"), "2024-01-01", "2024-12-31", false)),
                List.of()), LOAD_DATE);
        sync.sync(new CareerGraph(
                new Employee("V912", "타팀", 8.0, List.of("J05"), List.of("G3"), List.of("SS10")),
                List.of(participation("P1003", "V912:1", "C03", "SK브로드밴드", "D02", "R05",
                        List.of("S002"), "2024-01-01", "2024-12-31", false)),
                List.of()), LOAD_DATE);

        // 팀장(V910)은 본인 + 팀원(V911) 2명만 집계하고, 타팀(V912)의 S002/C03은 포함되지 않는다.
        search(Role.TEAM_LEAD, "V910", """
                {"type": "query", "intent": "skill_distribution", "filters": {}, "target": {}, "limit": 20}""")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.distribution.totalEmployees", is(2)))
                .andExpect(jsonPath("$.distribution.skills[*].id", is(List.of("S001"))))
                .andExpect(jsonPath("$.distribution.clients[*].id", is(List.of("C02"))));

        // 매칭 0건도 오류나 PLANNED가 아닌 정상 OK + 빈 막대다.
        search(Role.HR, null, """
                {"type": "query", "intent": "skill_distribution",
                 "filters": {"clientIds": ["C99"]}, "target": {}, "limit": 20}""")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status", is("OK")))
                .andExpect(jsonPath("$.distribution.totalEmployees", is(0)))
                .andExpect(jsonPath("$.distribution.skills", hasSize(0)));
    }

    private ResultActions search(Role role, String employeeId, String body) throws Exception {
        String token = tokens.issue(new User(1L, "user@sk.com", null, "테스터", role, employeeId));
        return mockMvc.perform(post("/api/graph/search")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                .contentType(MediaType.APPLICATION_JSON)
                .content(body));
    }

    private static SkillLink profileSkill(String skillId, String name, String evidenceId) {
        return new SkillLink(new Skill(skillId, name, skillId), SkillOrigin.PROFILE,
                List.of(evidenceId), FactSource.JEV, 0.9);
    }

    private static Participation participation(String projectId, String rowId, String clientId, String clientName,
                                               String domainId, String roleId, List<String> skillIds,
                                               String start, String end, boolean ongoing) {
        var project = new Project(projectId, projectId, "구축", 2024, false, List.of(domainId),
                List.of(new Client(clientId, clientName, "SK그룹")));
        return new Participation(project, rowId, List.of(roleId), skillIds,
                LocalDate.parse(start), end == null ? null : LocalDate.parse(end),
                ongoing, null, FactSource.JEV, 0.9);
    }
}
