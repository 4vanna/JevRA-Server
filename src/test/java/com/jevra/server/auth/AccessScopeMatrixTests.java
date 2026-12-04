package com.jevra.server.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsInAnyOrder;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.is;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jevra.server.TestcontainersConfiguration;
import com.jevra.server.graph.CareerGraph;
import com.jevra.server.graph.CareerGraph.Client;
import com.jevra.server.graph.CareerGraph.Employee;
import com.jevra.server.graph.CareerGraph.FactSource;
import com.jevra.server.graph.CareerGraph.Participation;
import com.jevra.server.graph.CareerGraph.Project;
import com.jevra.server.graph.GraphSyncService;
import com.jevra.server.service.GraphSearchCall;
import com.jevra.server.service.GraphSearchService;
import com.jevra.server.user.Role;
import com.jevra.server.user.User;
import jakarta.validation.Validator;
import java.time.LocalDate;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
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
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.testcontainers.neo4j.Neo4jContainer;
import org.testcontainers.utility.DockerImageName;
import tools.jackson.databind.json.JsonMapper;

/**
 * 역할 4종 × 프로필·그래프·검색 API 권한 매트릭스 (#84, NFR-02).
 * HR·PM은 전사, 팀장은 담당 팀원과 본인, 직원은 본인만 보고, 권한 밖 직원은 결과에서 빠지거나 403이다.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import({TestcontainersConfiguration.class, AccessScopeMatrixTests.Neo4jConfig.class})
class AccessScopeMatrixTests {
    @TestConfiguration(proxyBeanMethods = false)
    static class Neo4jConfig {
        @Bean
        @ServiceConnection
        Neo4jContainer neo4jContainer() {
            return new Neo4jContainer(DockerImageName.parse("neo4j:5.26.32"));
        }
    }

    /** 팀 T801: 팀장 V800(자기 팀 소속), 팀원 V801. 다른 팀 T802: 팀장 V850, 팀원 V851. */
    private static final String LEADER = "V800";
    private static final String MEMBER = "V801";
    private static final String OTHER = "V851";

    private static final List<Viewer> VIEWERS = List.of(
            new Viewer(Role.HR, null, List.of(LEADER, MEMBER, OTHER)),
            new Viewer(Role.PM, null, List.of(LEADER, MEMBER, OTHER)),
            new Viewer(Role.TEAM_LEAD, LEADER, List.of(LEADER, MEMBER)),
            new Viewer(Role.EMPLOYEE, MEMBER, List.of(MEMBER)));

    @Autowired
    MockMvc mockMvc;

    @Autowired
    AccessTokenIssuer tokens;

    @Autowired
    GraphSearchService searchService;

    @Autowired
    JsonMapper jsonMapper;

    @Autowired
    Validator validator;

    @Autowired
    GraphSyncService sync;

    @Autowired
    Neo4jClient neo4j;

    @Autowired
    JdbcClient jdbc;

    @BeforeEach
    void setUp() {
        neo4j.query("MATCH (n) DETACH DELETE n").run();
        team("T801", LEADER, LEADER, MEMBER);
        team("T802", "V850", OTHER);
        // 세 사람 모두 같은 프로젝트 P0801에 참여했다.
        for (String id : List.of(LEADER, MEMBER, OTHER)) {
            load(id);
        }
    }

    @AfterEach
    void removeTeams() {
        jdbc.sql("DELETE FROM organization_membership WHERE id LIKE 'OM8-%'").update();
        jdbc.sql("DELETE FROM team WHERE id IN ('T801', 'T802')").update();
        jdbc.sql("DELETE FROM employee WHERE id IN ('V800', 'V801', 'V850', 'V851')").update();
    }

    @Test
    void searchShowsOnlyEmployeesInScope() throws Exception {
        for (Viewer viewer : VIEWERS) {
            search(viewer, """
                    {"type": "query", "intent": "employee_search", "filters": {"skillIds": ["S001"]}}""")
                    .andExpect(jsonPath("$.results[*].employeeId", is(viewer.visible())))
                    .andExpect(jsonPath("$.graph.nodes[*].id", is(ids(viewer.visible()))));
            // 프로젝트는 누구나 보지만 참여자 목록에는 범위 안 직원만 나온다.
            search(viewer, """
                    {"type": "query", "intent": "project_review", "filters": {"projectIds": ["P0801"]}}""")
                    .andExpect(jsonPath("$.results[0].projectId", is("P0801")))
                    .andExpect(jsonPath("$.results[0].participants[*].employeeId", is(viewer.visible())));
            search(viewer, """
                    {"type": "query", "intent": "similar_experience", "target": {"similarToProjectId": "P0801"}}""")
                    .andExpect(jsonPath("$.results[*].employeeId", is(viewer.visible())));
            search(viewer, """
                    {"type": "query", "intent": "employee_detail", "target": {"employeeId": "V851"}}""")
                    .andExpect(jsonPath("$.results", hasSize(viewer.sees(OTHER) ? 1 : 0)));
        }
    }

    @Test
    void graphShowsOnlyEmployeesInScope() throws Exception {
        for (Viewer viewer : VIEWERS) {
            perform(viewer, get("/api/v1/graph/overview?nodeTypes=EMPLOYEE")).andExpect(status().isOk())
                    .andExpect(jsonPath("$.nodes[*].id", containsInAnyOrder(ids(viewer.visible()).toArray())))
                    .andExpect(jsonPath("$.countsByType.EMPLOYEE", is(viewer.visible().size())));
            // 프로젝트의 이웃 수에도 범위 밖 직원은 세지 않는다 (직원 + 고객사).
            perform(viewer, get("/api/v1/graph/overview?nodeTypes=PROJECT"))
                    .andExpect(jsonPath("$.nodes[0].degree", is(viewer.visible().size() + 1)));
            perform(viewer, get("/api/v1/graph?nodeTypes=EMPLOYEE,PROJECT")).andExpect(status().isOk())
                    .andExpect(jsonPath("$.nodes[?(@.type == 'EMPLOYEE')].id",
                            containsInAnyOrder(ids(viewer.visible()).toArray())));
            perform(viewer, get("/api/v1/graph/nodes/PROJECT:P0801/neighbors?types=PARTICIPATED_IN"))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.nodes[*].id", containsInAnyOrder(ids(viewer.visible()).toArray())));
            perform(viewer, get("/api/v1/graph/nodes/PROJECT:P0801"))
                    .andExpect(jsonPath("$.neighborCounts.EMPLOYEE", is(viewer.visible().size())));
            // 같이 일한 사람(WORKED_WITH)으로도 범위 밖 직원이 드러나지 않는다.
            perform(viewer, get("/api/v1/graph/nodes/EMPLOYEE:" + MEMBER + "/neighbors?types=WORKED_WITH"))
                    .andExpect(jsonPath("$.nodes[*].id", containsInAnyOrder(
                            ids(viewer.visible().stream().filter(id -> !id.equals(MEMBER)).toList()).toArray())));
        }
    }

    @Test
    void openingAnEmployeeOutsideTheScopeIsForbidden() throws Exception {
        for (Viewer viewer : VIEWERS) {
            for (String path : List.of("/api/v1/graph/nodes/EMPLOYEE:V851", "/api/v1/graph/nodes/EMPLOYEE:V851/neighbors",
                    "/api/v1/graph?centerNodeId=EMPLOYEE:V851")) {
                ResultActions result = perform(viewer, get(path));
                if (viewer.sees(OTHER)) {
                    result.andExpect(status().isOk());
                } else {
                    result.andExpect(status().isForbidden()).andExpect(jsonPath("$.code", is("AUTH_FORBIDDEN")));
                }
            }
            // 본인은 누구나 연다.
            if (viewer.employeeId() != null) {
                perform(viewer, get("/api/v1/graph/nodes/EMPLOYEE:" + viewer.employeeId())).andExpect(status().isOk());
            }
        }
    }

    @Test
    void hrOnlyApisRejectOtherRoles() throws Exception {
        for (Viewer viewer : VIEWERS) {
            for (String path : List.of("/api/v1/admin/users", "/api/v1/reviews", "/api/v1/decisions",
                    "/api/v1/review-clusters")) {
                int status = perform(viewer, get(path)).andReturn().getResponse().getStatus();
                if (viewer.role() == Role.HR) {
                    // 사용자 관리는 DB의 활성 HR 계정인지도 확인하므로(#79) 토큰만 있는 시험 사용자는 제외한다.
                    if (!path.startsWith("/api/v1/admin/")) {
                        assertThat(status).as(viewer.role() + " " + path).isNotEqualTo(403);
                    }
                } else {
                    assertThat(status).as(viewer.role() + " " + path).isEqualTo(403);
                }
            }
        }
    }

    /** 검색은 챗봇 질의 안에서 서비스로 직접 호출된다 (HTTP 주소 없음). */
    private ResultActions search(Viewer viewer, String body) throws Exception {
        return new GraphSearchCall(searchService, jsonMapper, validator)
                .search(new com.jevra.server.service.Viewer(viewer.role(), viewer.employeeId()), body)
                .andExpect(status().isOk());
    }

    private ResultActions perform(Viewer viewer, MockHttpServletRequestBuilder request) throws Exception {
        String token = tokens.issue(new User(1L, "test@sk.com", null, "테스트", viewer.role(), viewer.employeeId()));
        return mockMvc.perform(request.header(HttpHeaders.AUTHORIZATION, "Bearer " + token));
    }

    private static List<String> ids(List<String> employeeIds) {
        return employeeIds.stream().map(id -> "EMPLOYEE:" + id).toList();
    }

    private void load(String employeeId) {
        var project = new Project("P0801", "차세대 구축", "구축", 2026, false, List.of("D01"),
                List.of(new Client("C02", "SK텔레콤", "SK그룹")));
        var participation = new Participation(project, employeeId + ":1", List.of("R14"), List.of("S001"),
                LocalDate.of(2026, 1, 1), LocalDate.of(2026, 2, 1), false, null, FactSource.JEV, 0.9);
        var employee = new Employee(employeeId, employeeId, 10.0, List.of("J05"), List.of("G3"), List.of("SS10"));
        sync.sync(new CareerGraph(employee, List.of(participation), List.of()), LocalDate.of(2026, 11, 30));
    }

    /** 팀과 현재 팀원을 PostgreSQL에 넣는다. */
    private void team(String teamId, String leaderId, String... memberIds) {
        employee(leaderId);
        jdbc.sql("INSERT INTO team (id, name, leader_employee_id) VALUES (?, ?, ?)")
                .params(teamId, teamId, leaderId).update();
        for (String memberId : memberIds) {
            employee(memberId);
            jdbc.sql("INSERT INTO organization_membership (id, employee_id, team_id, start_date, is_current) "
                            + "VALUES (?, ?, ?, DATE '2025-01-01', TRUE)")
                    .params("OM8-" + teamId + "-" + memberId, memberId, teamId).update();
        }
    }

    private void employee(String employeeId) {
        jdbc.sql("INSERT INTO employee (id, display_name) VALUES (?, ?) ON CONFLICT DO NOTHING")
                .params(employeeId, employeeId).update();
    }

    /** @param visible 이 사용자가 볼 수 있는 직원 (ID 순) */
    private record Viewer(Role role, String employeeId, List<String> visible) {
        boolean sees(String id) {
            return visible.contains(id);
        }
    }
}
