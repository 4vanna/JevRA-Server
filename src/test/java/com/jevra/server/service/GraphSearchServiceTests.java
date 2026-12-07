package com.jevra.server.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.jevra.server.dto.GraphData;
import com.jevra.server.dto.GraphSearchRequest;
import com.jevra.server.dto.GraphSearchRequest.Filters;
import com.jevra.server.dto.GraphSearchRequest.Target;
import com.jevra.server.dto.GraphSearchResponse;
import com.jevra.server.dto.GraphSearchResponse.Status;
import com.jevra.server.profile.ProfileAccessScope;
import com.jevra.server.repository.GraphSearchRepository;
import com.jevra.server.repository.GraphSearchRepository.Query;
import com.jevra.server.user.Role;
import java.time.YearMonth;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.IntStream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.MockitoAnnotations;
import org.springframework.web.server.ResponseStatusException;

class GraphSearchServiceTests {
    private static final Viewer LEADER = new Viewer(Role.TEAM_LEAD, "V100");
    private static final Viewer HR = new Viewer(Role.HR, "V900");

    @Mock
    private GraphSearchRepository repository;

    @Mock
    private TeamMemberRepository teamMembers;

    private GraphSearchService service;

    @BeforeEach
    void setUp() {
        MockitoAnnotations.openMocks(this);
        service = new GraphSearchService(repository, teamMembers, new ProfileAccessScope(teamMembers));
        when(repository.execute(any(), anyMap())).thenReturn(List.of());
    }

    @Test
    void mapsTheStandardIdContractToCypherParameters() {
        Filters filters = new Filters(
                List.of("S070"),
                List.of("MS127"),
                List.of(List.of("S009", "S010")),
                "any",
                List.of("R01"),
                List.of("D07", "D08"),
                List.of("C02"),
                List.of("P0001"),
                List.of("CE001"),
                List.of("J05"),
                List.of("SS13"),
                List.of("G3"),
                List.of("T01"),
                5,
                12,
                "total",
                new Filters.Period(YearMonth.of(2021, 1), null),
                new Filters.Period(YearMonth.of(2027, 3), YearMonth.of(2027, 4)),
                "ended");

        service.search(request("employee_search", filters, new Target(null, null, " V069 "), 12), HR);

        assertThat(parameters(Query.EMPLOYEE_SEARCH))
                .containsEntry("skillIds", List.of("S070"))
                .containsEntry("memberSkillIds", List.of("MS127"))
                .containsEntry("personSkills", List.of(List.of("S009", "S010")))
                .containsEntry("skillMatch", "any")
                .containsEntry("domainIds", List.of("D07", "D08"))
                .containsEntry("minCareerYears", 5)
                .containsEntry("maxCareerYears", 12)
                .containsEntry("periodFrom", "2021-01")
                .containsEntry("periodTo", null)
                .containsEntry("availableBy", "2027-04")
                .containsEntry("ongoingAt", null)
                .containsEntry("employeeName", "V069")
                .containsEntry("limit", 12)
                .hasEntrySatisfying("endedBefore", today -> assertThat((String) today).matches("\\d{4}-\\d{2}-\\d{2}"));
    }

    @Test
    void mapsOngoingProjectStatusToOngoingAt() {
        Filters filters = new Filters(null, null, null, null, null, null, null, null, null, null, null, null, null,
                null, null, null, null, null, "ongoing");

        service.search(request("employee_search", filters, Target.EMPTY, null), HR);

        assertThat(parameters(Query.EMPLOYEE_SEARCH))
                .containsEntry("endedBefore", null)
                .hasEntrySatisfying("ongoingAt", today -> assertThat((String) today).matches("\\d{4}-\\d{2}-\\d{2}"));
    }

    @Test
    void capsEmployeeSearchAtFiftyAndAllowsOneThousandForAggregates() {
        service.search(request("employee_search", Filters.EMPTY, Target.EMPTY, 500), HR);
        assertThat(parameters(Query.EMPLOYEE_SEARCH)).containsEntry("limit", 50);

        clearInvocations(repository);
        service.search(request("project_review", Filters.EMPTY, Target.EMPTY, 500), HR);
        assertThat(parameters(Query.PROJECT_REVIEW)).containsEntry("limit", 500);

        clearInvocations(repository);
        service.search(request("project_review", Filters.EMPTY, Target.EMPTY, 2000), HR);
        assertThat(parameters(Query.PROJECT_REVIEW)).containsEntry("limit", 1000);

        assertThat(request("skill_distribution", Filters.EMPTY, Target.EMPTY, 500).resultLimit()).isEqualTo(500);
        assertThat(request("skill_distribution", Filters.EMPTY, Target.EMPTY, 2000).resultLimit()).isEqualTo(1000);
    }

    @Test
    void addsRankingEvidenceToEmployees() {
        var employee = new HashMap<String, Object>();
        employee.put("employeeId", "V001");
        employee.put("careerYears", null);
        when(repository.execute(eq(Query.EMPLOYEE_SEARCH), anyMap())).thenReturn(List.of(employee));
        var projects = List.of(Map.of("projectId", "P0001"));
        when(repository.execute(Query.CANDIDATE_EVIDENCE, Map.of("employeeIds", List.of("V001")))).thenReturn(List.of(
                Map.of("employeeId", "V001", "jobIds", List.of("J02", "J05"), "skillsetIds", List.of("SS10"),
                        "memberSkillIds", List.of("MS132"), "projects", projects)));

        var candidate = service.search(request("employee_search", Filters.EMPTY, Target.EMPTY, null), HR)
                .results().get(0);

        assertThat(candidate)
                .containsEntry("employeeId", "V001")
                .containsEntry("careerYears", null)
                .containsEntry("availableFrom", null)
                .containsEntry("jobIds", List.of("J02", "J05"))
                .doesNotContainKey("jobId")
                .containsEntry("skillsetIds", List.of("SS10"))
                .containsEntry("memberSkillIds", List.of("MS132"))
                .containsEntry("projects", projects);
    }

    @Test
    void showsTenNodesInResultOrderButKeepsAllResults() {
        List<Map<String, Object>> results = IntStream.range(0, 20)
                .mapToObj(i -> Map.<String, Object>of("employeeId", "V" + (100 + i))).toList();
        when(repository.execute(eq(Query.EMPLOYEE_SEARCH), anyMap())).thenReturn(results);
        when(repository.execute(eq(Query.GRAPH_SEARCH_NODES), anyMap())).thenAnswer(call -> {
            Map<String, Object> parameters = call.getArgument(1);
            var ids = new ArrayList<Object>((List<?>) parameters.get("employeeIds"));
            Collections.reverse(ids);
            return ids.stream().map(id -> Map.of(
                    "node", Map.of("id", "EMPLOYEE:" + id, "type", "EMPLOYEE", "label", id),
                    "edges", "V100".equals(id)
                            ? List.of(Map.of("relationshipType", "WORKED_WITH", "target", "EMPLOYEE:V101"))
                            : List.of())).toList();
        });

        var response = service.search(request("employee_search", Filters.EMPTY, Target.EMPTY, null), HR);

        assertThat(response.status()).isEqualTo(Status.OK);
        assertThat(response.results()).hasSize(20);
        assertThat(response.graph().nodes()).hasSize(10).extracting(GraphData.Node::type).containsOnly("EMPLOYEE");
        assertThat(response.graph().nodes().get(0).id()).isEqualTo("EMPLOYEE:V100");
        assertThat(response.graph().edges()).containsExactly(new GraphData.Edge(
                "EMPLOYEE:V100-WORKED_WITH-EMPLOYEE:V101", "WORKED_WITH", "EMPLOYEE:V100", "EMPLOYEE:V101"));
    }

    @Test
    void findsSimilarExperienceFromAProject() {
        service.search(request("similar_experience", Filters.EMPTY, new Target(null, "P0001", null), null), HR);

        verify(repository, never()).execute(eq(Query.EMPLOYEE_SEARCH), anyMap());
        assertThat(parameters(Query.PROJECT_RECOMMENDATION))
                .containsEntry("projectId", "P0001")
                .containsEntry("employeeIds", null)
                .containsEntry("limit", 20);
    }

    @Test
    void keepsOtherConditionsWhenFindingSimilarExperience() {
        when(repository.execute(eq(Query.EMPLOYEE_SEARCH), anyMap())).thenReturn(List.of(Map.of("employeeId", "V001")));

        service.search(request("similar_experience", skills("S001"), new Target(null, "P0001", null), null),
                HR);

        assertThat(parameters(Query.PROJECT_RECOMMENDATION)).containsEntry("employeeIds", List.of("V001"));
    }

    @Test
    void searchesByConditionsWhenThereIsNoProjectToCompare() {
        service.search(request("similar_experience", skills("S001"), Target.EMPTY, null), HR);

        assertThat(parameters(Query.EMPLOYEE_SEARCH)).containsEntry("skillIds", List.of("S001"));
        verify(repository, never()).execute(eq(Query.PROJECT_RECOMMENDATION), anyMap());
    }

    @Test
    void findsAvailableStaffWithinTheViewersScope() {
        when(teamMembers.currentMembers("V100")).thenReturn(List.of("V101"));

        var response = service.search(request("available_staff", skills("S001"), Target.EMPTY, null), LEADER);

        assertThat(response.status()).isEqualTo(Status.OK);
        // 단기 지원과 달리 팀원만이 아니라 조회 범위 전체(팀장은 팀원과 본인)에서 찾는다.
        assertThat(parameters(Query.EMPLOYEE_SEARCH))
                .containsEntry("skillIds", List.of("S001"))
                .containsEntry("availableBy", YearMonth.now(ZoneId.of("Asia/Seoul")).toString());
        assertThat((List<Object>) parameters(Query.EMPLOYEE_SEARCH).get("employeeIds")).containsExactlyInAnyOrder("V100", "V101");

        clearInvocations(repository);
        service.search(request("available_staff", skills("S001"), Target.EMPTY, null), HR);
        assertThat(parameters(Query.EMPLOYEE_SEARCH)).containsEntry("employeeIds", null);
    }

    @Test
    void tellsThatOtherPurposesArePlanned() {
        for (String intent : List.of("skill_distribution")) {
            var response = service.search(request(intent, skills("S001"), Target.EMPTY, null), HR);

            assertThat(response.status()).isEqualTo(Status.PLANNED);
            assertThat(response.message()).isNotBlank();
            assertThat(response.results()).isEmpty();
            assertThat(response.graph().nodes()).isEmpty();
        }
        verify(repository, never()).execute(any(), anyMap());
    }

    @Test
    void searchesAllEmployeesOutsideShortTermSupport() {
        service.search(request("employee_search", skills("S001"), Target.EMPTY, null), HR);

        assertThat(parameters(Query.EMPLOYEE_SEARCH)).containsEntry("employeeIds", null);
        verify(teamMembers, never()).currentMembers(any());
    }

    @Test
    void searchesOnlyWithinTheViewersScope() {
        when(teamMembers.currentMembers("V100")).thenReturn(List.of("V102", "V101"));
        var cases = new LinkedHashMap<Viewer, List<String>>();
        // 팀장은 담당 팀원과 본인, 직원은 본인만, 역할을 모르면 아무도 찾지 않는다.
        cases.put(LEADER, List.of("V100", "V101", "V102"));
        cases.put(new Viewer(Role.EMPLOYEE, "V200"), List.of("V200"));
        cases.put(new Viewer(Role.EMPLOYEE, null), List.of());
        cases.put(Viewer.NONE, List.of());
        cases.put(new Viewer(Role.PM, null), null);
        cases.forEach((viewer, expected) -> {
            for (String intent : List.of("employee_search", "project_review")) {
                clearInvocations(repository);
                service.search(request(intent, skills("S001"), Target.EMPTY, null), viewer);
                Query query = intent.equals("employee_search") ? Query.EMPLOYEE_SEARCH : Query.PROJECT_REVIEW;
                assertThat(parameters(query)).as(viewer + " " + intent).containsEntry("employeeIds", expected);
            }
            clearInvocations(repository);
            service.search(request("similar_experience", Filters.EMPTY, new Target(null, "P0001", null), null), viewer);
            assertThat(parameters(Query.PROJECT_RECOMMENDATION)).as(viewer.toString())
                    .containsEntry("employeeIds", expected);
        });
    }

    @Test
    void employeeDetailOutsideTheScopeIsEmpty() {
        var response = service.search(
                request("employee_detail", Filters.EMPTY, new Target("V300", null, null), null),
                new Viewer(Role.EMPLOYEE, "V200"));

        assertThat(response.results()).isEmpty();
        assertThat(response.graph().nodes()).isEmpty();
        verify(repository, never()).execute(any(), anyMap());

        service.search(request("employee_detail", Filters.EMPTY, new Target("V200", null, null), null),
                new Viewer(Role.EMPLOYEE, "V200"));
        assertThat(parameters(Query.EMPLOYEE_DETAIL)).containsEntry("employeeId", "V200");
    }

    @Test
    void shortTermSupportSearchesOnlyTheLeadersCurrentMembers() {
        when(teamMembers.currentMembers("V100")).thenReturn(List.of("V101", "V102"));
        var availability = new Filters.Period(YearMonth.of(2027, 1), YearMonth.of(2027, 1));
        Filters filters = new Filters(List.of("S001"), null, null, null, null, null, null, null, null, null, null,
                null, null, null, null, null, null, availability, null);

        var response = service.search(request("short_term_support", filters, Target.EMPTY, null), LEADER);

        assertThat(response.status()).isEqualTo(Status.OK);
        assertThat(parameters(Query.EMPLOYEE_SEARCH))
                .containsEntry("employeeIds", List.of("V101", "V102"))
                .containsEntry("skillIds", List.of("S001"))
                .containsEntry("availableBy", "2027-01");
    }

    @Test
    void shortTermSupportMeansThisMonthWhenNoTimeIsGiven() {
        when(teamMembers.currentMembers("V100")).thenReturn(List.of("V101"));

        service.search(request("short_term_support", Filters.EMPTY, Target.EMPTY, null), LEADER);

        assertThat(parameters(Query.EMPLOYEE_SEARCH))
                .containsEntry("availableBy", YearMonth.now(ZoneId.of("Asia/Seoul")).toString());
    }

    @Test
    void shortTermSupportIsOnlyForTeamLeads() {
        for (Viewer viewer : List.of(new Viewer(Role.HR, "V100"), new Viewer(Role.PM, null),
                new Viewer(Role.EMPLOYEE, "V100"), new Viewer(Role.TEAM_LEAD, null), Viewer.NONE)) {
            var response = service.search(request("short_term_support", Filters.EMPTY, Target.EMPTY, null), viewer);

            assertThat(response.status()).isEqualTo(Status.NO_TEAM);
            assertThat(response.message()).isEqualTo(GraphSearchResponse.NOT_TEAM_LEAD);
            assertThat(response.results()).isEmpty();
            assertThat(response.graph().nodes()).isEmpty();
        }
        verify(teamMembers, never()).currentMembers(any());
        verify(repository, never()).execute(any(), anyMap());
    }

    @Test
    void shortTermSupportTellsWhenTheTeamHasNoMembers() {
        when(teamMembers.currentMembers("V100")).thenReturn(List.of());

        var response = service.search(request("short_term_support", Filters.EMPTY, Target.EMPTY, null), LEADER);

        assertThat(response.status()).isEqualTo(Status.NO_TEAM);
        assertThat(response.message()).isEqualTo(GraphSearchResponse.NO_TEAM_MEMBERS);
        verify(repository, never()).execute(any(), anyMap());
    }

    @Test
    void requiresAnEmployeeForDetail() {
        assertThatThrownBy(() -> service.search(
                request("employee_detail", Filters.EMPTY, Target.EMPTY, null), HR))
                .isInstanceOf(ResponseStatusException.class)
                .hasMessageContaining("target.employeeId");
    }

    @Test
    void rejectsAnInvertedPeriod() {
        var inverted = new Filters.Period(YearMonth.of(2024, 2), YearMonth.of(2024, 1));
        Filters filters = new Filters(null, null, null, null, null, null, null, null, null, null, null, null, null,
                null, null, null, inverted, null, null);

        assertThatThrownBy(() -> service.search(request("employee_search", filters, Target.EMPTY, null), HR))
                .isInstanceOf(ResponseStatusException.class)
                .hasMessageContaining("period.from");
    }

    @Test
    void rejectsAnInvertedCareerRange() {
        for (int[] bounds : List.of(new int[] {10, 5}, new int[] {5, 5})) {
            Filters filters = new Filters(null, null, null, null, null, null, null, null, null, null, null, null, null,
                    bounds[0], bounds[1], null, null, null, null);

            assertThatThrownBy(() -> service.search(request("employee_search", filters, Target.EMPTY, null), HR))
                    .isInstanceOf(ResponseStatusException.class)
                    .hasMessageContaining("minCareerYears");
        }
    }

    private Map<String, Object> parameters(Query query) {
        @SuppressWarnings("unchecked")
        ArgumentCaptor<Map<String, Object>> parameters = ArgumentCaptor.forClass(Map.class);
        verify(repository).execute(eq(query), parameters.capture());
        return parameters.getValue();
    }

    private static Filters skills(String... ids) {
        return new Filters(List.of(ids), null, null, null, null, null, null, null, null, null, null, null, null, null,
                null, null, null, null, null);
    }

    private static GraphSearchRequest request(String intent, Filters filters, Target target, Integer limit) {
        return new GraphSearchRequest("query", null, intent, filters, target, List.of(), limit);
    }
}
