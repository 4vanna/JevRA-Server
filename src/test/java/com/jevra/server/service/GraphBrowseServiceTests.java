package com.jevra.server.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.jevra.server.repository.GraphSearchRepository;
import com.jevra.server.repository.GraphSearchRepository.Query;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mock;
import org.mockito.MockitoAnnotations;
import org.springframework.web.server.ResponseStatusException;

class GraphBrowseServiceTests {
    @Mock
    private GraphSearchRepository repository;

    private GraphBrowseService service;

    @BeforeEach
    void setUp() {
        MockitoAnnotations.openMocks(this);
        service = new GraphBrowseService(repository);
    }

    @Test
    void convertsBrowseRowsToGraphData() {
        when(repository.execute(Query.GRAPH_BROWSE, Map.of("nodeId", "V001", "limit", 20)))
                .thenReturn(List.of(Map.of(
                        "source", Map.of("id", "Employee:V001", "type", "Employee", "label", "홍길동"),
                        "target", Map.of("id", "Skill:S070", "type", "Skill", "label", "Java"),
                        "relationshipType", "HAS_SKILL",
                        "outgoing", true)));

        var response = service.browse(" V001 ", 20);

        assertThat(response.nodes()).hasSize(2);
        assertThat(response.edges()).containsExactly(
                new com.jevra.server.dto.GraphData.Edge("Employee:V001", "Skill:S070", "HAS_SKILL"));
    }

    @Test
    void showsAtMostLimitNodes() {
        var rows = java.util.stream.IntStream.range(0, 30).mapToObj(i -> Map.<String, Object>of(
                "source", Map.of("id", "Employee:V001", "type", "Employee", "label", "홍길동"),
                "target", Map.of("id", "Project:P" + i, "type", "Project", "label", "P" + i),
                "relationshipType", "PARTICIPATED_IN",
                "outgoing", true)).toList();
        when(repository.execute(Query.GRAPH_BROWSE, Map.of("nodeId", "", "limit", 10))).thenReturn(rows);

        var response = service.browse(null, 10);

        assertThat(response.nodes()).hasSize(10);
        assertThat(response.edges()).hasSize(9);
    }

    @Test
    void returnsNodePropertiesAndConnections() {
        when(repository.execute(Query.GRAPH_NODE_DETAIL, Map.of("nodeId", "V001", "types", List.of(), "offset", 0, "limit", 10)))
                .thenReturn(List.of(Map.of(
                        "node", Map.of("id", "Employee:V001", "type", "Employee", "label", "홍길동"),
                        "properties", Map.of("employeeId", "V001"),
                        "connections", List.of(Map.of(
                                "node", Map.of("id", "Skill:S070", "type", "Skill", "label", "Java"),
                                "relationshipType", "HAS_SKILL",
                                "outgoing", true)))));

        var response = service.detail("V001", List.of(), 0, 10);

        assertThat(response.properties()).containsEntry("employeeId", "V001");
        assertThat(response.connections()).hasSize(1);
    }

    @Test
    void returnsNotFoundForUnknownNode() {
        when(repository.execute(Query.GRAPH_NODE_DETAIL, Map.of("nodeId", "missing", "types", List.of(), "offset", 0, "limit", 10)))
                .thenReturn(List.of());

        assertThatThrownBy(() -> service.detail("missing", List.of(), 0, 10))
                .isInstanceOf(ResponseStatusException.class)
                .hasMessageContaining("404");
        verify(repository).execute(Query.GRAPH_NODE_DETAIL, Map.of("nodeId", "missing", "types", List.of(), "offset", 0, "limit", 10));
    }
}
