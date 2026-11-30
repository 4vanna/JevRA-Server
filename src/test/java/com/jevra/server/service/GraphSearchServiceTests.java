package com.jevra.server.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.jevra.server.dto.GraphSearchRequest;
import com.jevra.server.dto.GraphSearchRequest.Filters;
import com.jevra.server.dto.GraphSearchRequest.Target;
import com.jevra.server.repository.GraphSearchRepository;
import com.jevra.server.repository.GraphSearchRepository.Query;
import java.time.YearMonth;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.MockitoAnnotations;
import org.springframework.web.server.ResponseStatusException;

class GraphSearchServiceTests {
    @Mock
    private GraphSearchRepository repository;

    private GraphSearchService service;

    @BeforeEach
    void setUp() {
        MockitoAnnotations.openMocks(this);
        service = new GraphSearchService(repository);
        when(repository.execute(org.mockito.ArgumentMatchers.eq(Query.EMPLOYEE_SEARCH), anyMap()))
                .thenReturn(List.of());
    }

    @Test
    void mapsTheStandardIdContractToCypherParameters() {
        Filters filters = new Filters(
                List.of("S070"),
                List.of("MS127"),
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
                "total",
                new Filters.Period(YearMonth.of(2021, 1), null));
        GraphSearchRequest request = new GraphSearchRequest(
                "query", "c-001", "employee_search", "conditions",
                filters, Target.EMPTY, List.of(), 12);

        service.search(request);

        @SuppressWarnings("unchecked")
        ArgumentCaptor<Map<String, Object>> parameters = ArgumentCaptor.forClass(Map.class);
        verify(repository).execute(org.mockito.ArgumentMatchers.eq(Query.EMPLOYEE_SEARCH), parameters.capture());
        assertThat(parameters.getValue())
                .containsEntry("skillIds", List.of("S070"))
                .containsEntry("memberSkillIds", List.of("MS127"))
                .containsEntry("skillMatch", "any")
                .containsEntry("domainIds", List.of("D07", "D08"))
                .containsEntry("periodFrom", "2021-01")
                .containsEntry("periodTo", null)
                .containsEntry("limit", 12);
    }

    @Test
    void showsTwelveNodesInResultOrderButKeepsAllResults() {
        List<Map<String, Object>> results = java.util.stream.IntStream.range(0, 20)
                .mapToObj(i -> Map.<String, Object>of("employeeId", "V" + (100 + i))).toList();
        when(repository.execute(org.mockito.ArgumentMatchers.eq(Query.EMPLOYEE_SEARCH), anyMap())).thenReturn(results);
        when(repository.execute(org.mockito.ArgumentMatchers.eq(Query.GRAPH_EXPAND), anyMap()))
                .thenAnswer(call -> {
                    Map<String, Object> parameters = call.getArgument(1);
                    return ((List<?>) parameters.get("employeeIds")).stream().map(id -> Map.of(
                            "root", node("Employee:" + id, "Employee"),
                            "neighbor", node("Project:P" + id, "Project"),
                            "relationshipType", "PARTICIPATED_IN",
                            "outgoing", true)).toList();
                });

        var response = service.search(employeeSearch());

        assertThat(response.results()).hasSize(20);
        assertThat(response.graph().nodes()).hasSize(12)
                .extracting(com.jevra.server.dto.GraphData.Node::type).containsOnly("Employee");
        assertThat(response.graph().nodes().get(0).id()).isEqualTo("Employee:V100");
        assertThat(response.graph().edges()).isEmpty();
    }

    @Test
    void fillsRemainingSlotsWithNeighbors() {
        when(repository.execute(org.mockito.ArgumentMatchers.eq(Query.EMPLOYEE_SEARCH), anyMap()))
                .thenReturn(List.of(Map.of("employeeId", "V001")));
        List<Map<String, Object>> rows = java.util.stream.IntStream.range(0, 20).mapToObj(i -> Map.<String, Object>of(
                "root", node("Employee:V001", "Employee"),
                "neighbor", node("Project:P" + i, "Project"),
                "relationshipType", "PARTICIPATED_IN",
                "outgoing", true)).toList();
        when(repository.execute(org.mockito.ArgumentMatchers.eq(Query.GRAPH_EXPAND), anyMap())).thenReturn(rows);

        var graph = service.search(employeeSearch()).graph();

        assertThat(graph.nodes()).hasSize(12);
        assertThat(graph.edges()).hasSize(11);
    }

    private static GraphSearchRequest employeeSearch() {
        Filters filters = new Filters(List.of("S001"), null, null, null, null, null, null, null, null, null, null,
                null, null, null, null);
        return new GraphSearchRequest("query", null, "employee_search", "conditions",
                filters, Target.EMPTY, List.of(), 20);
    }

    private static Map<String, Object> node(String id, String type) {
        return Map.of("id", id, "type", type, "label", id);
    }

    @Test
    void usesTargetForDetailIntent() {
        when(repository.execute(Query.PROJECT_DETAIL, Map.of("projectId", "P0001"))).thenReturn(List.of());
        GraphSearchRequest request = new GraphSearchRequest(
                "query", "c-002", "project_detail", "detail",
                Filters.EMPTY, new Target(null, "P0001"), List.of(), null);

        service.search(request);

        verify(repository).execute(Query.PROJECT_DETAIL, Map.of("projectId", "P0001"));
    }

    @Test
    void rejectsAnInvertedPeriod() {
        Filters filters = new Filters(
                null, null, null, null, null, null, null, null, null, null, null, null,
                null, null, new Filters.Period(YearMonth.of(2024, 2), YearMonth.of(2024, 1)));
        GraphSearchRequest request = new GraphSearchRequest(
                "query", null, "employee_search", "conditions",
                filters, Target.EMPTY, List.of(), null);

        assertThatThrownBy(() -> service.search(request))
                .isInstanceOf(ResponseStatusException.class)
                .hasMessageContaining("period.from");
    }
}

