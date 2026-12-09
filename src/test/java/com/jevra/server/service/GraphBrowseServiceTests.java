package com.jevra.server.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.jevra.server.dto.GraphData;
import com.jevra.server.profile.ProfileFileException;
import com.jevra.server.profile.ProfileAccessScope.Scope;
import com.jevra.server.repository.GraphSearchRepository;
import com.jevra.server.repository.GraphSearchRepository.Query;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.IntStream;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mock;
import org.mockito.MockitoAnnotations;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

class GraphBrowseServiceTests {
    private static final Scope ALL = Scope.all();

    @Mock
    private GraphSearchRepository repository;

    private GraphBrowseService service;

    @BeforeEach
    void setUp() {
        MockitoAnnotations.openMocks(this);
        service = new GraphBrowseService(repository);
    }

    @Test
    void convertsBrowseRowsToGraph() {
        center();
        browseReturns(row("EMPLOYEE:V001", "SKILL:S070", "HAS_SKILL"), row("EMPLOYEE:V001", "SKILL:S070", "HAS_SKILL"));

        var response = service.browse(ALL, " V001 ", 1, 10, 100, List.of());

        assertThat(response.truncated()).isFalse();
        assertThat(response.nodes()).extracting(GraphData.Node::id).containsExactly("EMPLOYEE:V001", "SKILL:S070");
        assertThat(response.nodes().get(0).properties()).containsEntry("employeeId", "V001");
        assertThat(response.edges()).containsExactly(new GraphData.Edge(
                "EMPLOYEE:V001-HAS_SKILL-SKILL:S070", "HAS_SKILL", "EMPLOYEE:V001", "SKILL:S070"));
    }

    @Test
    void tellsWhenNodesAreTruncated() {
        browseReturns(projects(30));

        var response = service.browse(ALL, null, 1, 10, 100, List.of());

        assertThat(response.nodes()).hasSize(10);
        assertThat(response.edges()).hasSize(9);
        assertThat(response.truncated()).isTrue();
    }

    @Test
    void tellsWhenEdgesAreTruncated() {
        center();
        browseReturns(projects(4));

        var response = service.browse(ALL, "V001", 1, 10, 3, List.of());

        assertThat(response.edges()).hasSize(3);
        assertThat(response.truncated()).isTrue();
    }

    @Test
    void stopsReadingWhenEdgesAreTruncated() {
        center();
        browseReturns(projects(4));

        assertThat(service.browse(ALL, "V001", 2, 10, 3, List.of()).truncated()).isTrue();
        verify(repository, times(1)).execute(eq(Query.GRAPH_BROWSE), anyMap());
        // 중심 노드를 찾을 때는 이웃 수를 세지 않는다.
        verify(repository, never()).execute(eq(Query.GRAPH_NODE_DETAIL), anyMap());
    }

    @Test
    void readsOnceMoreWhenEdgesExactlyFillTheLimit() {
        center();
        var first = row("EMPLOYEE:V001", "PROJECT:P0", "PARTICIPATED_IN");
        var second = row("PROJECT:P0", "CLIENT:C02", "FOR_CLIENT");
        when(repository.execute(eq(Query.GRAPH_BROWSE), anyMap()))
                .thenReturn(List.of(first)).thenReturn(List.of(first, second));

        var response = service.browse(ALL, "V001", 2, 10, 1, List.of());

        assertThat(response.edges()).hasSize(1);
        assertThat(response.truncated()).isTrue();
    }

    @Test
    void returnsEmptyGraphForUnknownCenter() {
        when(repository.execute(eq(Query.GRAPH_NODE), anyMap())).thenReturn(List.of());

        assertThat(service.browse(ALL, "missing", 1, 10, 100, List.of()).nodes()).isEmpty();
        verify(repository, never()).execute(eq(Query.GRAPH_BROWSE), anyMap());
    }

    @Test
    void returnsDetailWithNeighborCounts() {
        var parameters = new HashMap<String, Object>(Map.of("nodeId", "V001"));
        // 전사 조회 범위는 null이다.
        parameters.put("employeeIds", null);
        when(repository.execute(Query.GRAPH_NODE_DETAIL, parameters)).thenReturn(List.of(Map.of(
                "node", node("EMPLOYEE:V001"),
                "neighborCounts", List.of(Map.of("type", "PROJECT", "count", 8L)))));

        var response = service.detail(ALL, " V001 ");

        assertThat(response.id()).isEqualTo("EMPLOYEE:V001");
        assertThat(response.properties()).containsEntry("employeeId", "V001");
        assertThat(response.neighborCounts())
                .isEqualTo(Map.of("EMPLOYEE", 0, "PROJECT", 8, "SKILL", 0, "CLIENT", 0));
    }

    @Test
    void forbidsOpeningAnEmployeeOutsideTheScope() {
        var self = Scope.of(Set.of("V002"));
        when(repository.execute(eq(Query.GRAPH_NODE_DETAIL), anyMap()))
                .thenReturn(List.of(Map.of("node", node("EMPLOYEE:V001"), "neighborCounts", List.of())));
        when(repository.execute(eq(Query.GRAPH_NODE_NEIGHBORS), anyMap()))
                .thenReturn(List.of(Map.of("node", node("EMPLOYEE:V001"), "connections", List.of(), "total", 0)));
        when(repository.execute(eq(Query.GRAPH_NODE), anyMap()))
                .thenReturn(List.of(Map.of("node", node("EMPLOYEE:V001"))));

        for (ThrowingCallable call : List.<ThrowingCallable>of(
                () -> service.detail(self, "V001"),
                () -> service.neighbors(self, "V001", null, 10, List.of()),
                () -> service.browse(self, "V001", 1, 10, 100, List.of()))) {
            assertThatThrownBy(call).isInstanceOf(ProfileFileException.class)
                    .extracting("status").isEqualTo(HttpStatus.FORBIDDEN);
        }
        verify(repository, never()).execute(eq(Query.GRAPH_BROWSE), anyMap());
    }

    @Test
    void returnsNotFoundForUnknownNode() {
        when(repository.execute(any(), anyMap())).thenReturn(List.of());

        assertThatThrownBy(() -> service.detail(ALL, "missing"))
                .isInstanceOf(ResponseStatusException.class).hasMessageContaining("404");
        assertThatThrownBy(() -> service.neighbors(ALL, "missing", null, 10, List.of()))
                .isInstanceOf(ResponseStatusException.class).hasMessageContaining("404");
    }

    @Test
    void rejectsInvalidCursor() {
        for (String cursor : List.of("abc", "-1", "10001", "99999999999")) {
            assertThatThrownBy(() -> service.neighbors(ALL, "V001", cursor, 10, List.of()))
                    .isInstanceOf(ResponseStatusException.class).hasMessageContaining("400");
        }
    }

    @Test
    void mapsEmployeeScatterMetricsAndOmitsThemForOtherNodeTypes() {
        var employeeRow = new HashMap<String, Object>();
        employeeRow.put("id", "EMPLOYEE:V001");
        employeeRow.put("type", "EMPLOYEE");
        employeeRow.put("label", "홍길동");
        employeeRow.put("degree", 3L);
        employeeRow.put("careerYears", 8.5);
        employeeRow.put("ssIds", List.of("SS10", "SS20", "SS30"));
        employeeRow.put("ssLevels", List.of(2, 4, 5));
        employeeRow.put("ssCareerMonths", List.of(50, 50, -1));
        employeeRow.put("profileSkills", List.of(
                Map.of("id", "MS001", "level", 3L),
                Map.of("id", "MS002", "level", 2L),
                Map.of("id", "MS003", "level", 2L)));
        employeeRow.put("parts", List.of(Map.of(
                "p", "P1001",
                "skillIds", List.of("S001", "S009"),
                "start", "2025-01-01",
                "end", "2025-12-31")));
        var projectRow = Map.<String, Object>of(
                "id", "PROJECT:P1001", "type", "PROJECT", "label", "결제 고도화", "degree", 1L);
        when(repository.execute(eq(Query.GRAPH_OVERVIEW), anyMap())).thenReturn(List.of(employeeRow, projectRow));

        var response = service.overview(ALL, List.of(), false);

        assertThat(response.nodes()).hasSize(2);
        var employee = response.nodes().get(0);
        // 직무 경력(50개월)이 같으면 숙련도가 더 높은 SS20(level 4)을 주력 스킬셋으로 고른다.
        assertThat(employee.m()).isEqualTo(new com.jevra.server.dto.GraphOverviewResponse.Metrics(4, 4.2, 2.33, 8.5));
        assertThat(employee.ssIds()).containsExactly("SS10", "SS20", "SS30");
        assertThat(employee.ssLevels()).containsExactly(2, 4, 5);
        assertThat(employee.ssYears()).containsExactly(4.2, 4.2, null);
        assertThat(employee.pfIds()).containsExactly("MS001", "MS002", "MS003");
        assertThat(employee.pfLevels()).containsExactly(3, 2, 2);
        assertThat(employee.parts()).containsExactly(new com.jevra.server.dto.GraphOverviewResponse.Participation(
                "P1001", List.of("S001", "S009"), "2025-01-01", "2025-12-31"));

        var project = response.nodes().get(1);
        assertThat(project.m()).isNull();
        assertThat(project.ssIds()).isNull();
        assertThat(project.ssLevels()).isNull();
        assertThat(project.ssYears()).isNull();
        assertThat(project.pfIds()).isNull();
        assertThat(project.pfLevels()).isNull();
        assertThat(project.parts()).isNull();
    }

    @Test
    void cachesUnrestrictedOverviewUntilTtlOrEvictionAndSkipsRestrictedScope() {
        var now = new java.util.concurrent.atomic.AtomicLong(1_000L);
        var cachedService = new GraphBrowseService(repository, java.time.Duration.ofSeconds(60), now::get);
        when(repository.execute(eq(Query.GRAPH_OVERVIEW), anyMap())).thenReturn(List.of(
                Map.of("id", "PROJECT:P1", "type", "PROJECT", "label", "P1", "degree", 1L)));

        // 동일 전사 조회(노드 타입 순서 무관)는 캐시 적중
        var first = cachedService.overview(
                ALL, List.of(com.jevra.server.dto.GraphNodeType.PROJECT, com.jevra.server.dto.GraphNodeType.EMPLOYEE), false);
        var second = cachedService.overview(
                ALL, List.of(com.jevra.server.dto.GraphNodeType.EMPLOYEE, com.jevra.server.dto.GraphNodeType.PROJECT), false);
        assertThat(second).isSameAs(first);
        verify(repository, times(1)).execute(eq(Query.GRAPH_OVERVIEW), anyMap());

        // includeIsolated가 다르면 별도 키로 조회
        cachedService.overview(
                ALL, List.of(com.jevra.server.dto.GraphNodeType.EMPLOYEE, com.jevra.server.dto.GraphNodeType.PROJECT), true);
        verify(repository, times(2)).execute(eq(Query.GRAPH_OVERVIEW), anyMap());

        // 제한된 조회 범위(팀장/팀원)는 캐시하지 않음
        var restricted = Scope.of(Set.of("V001"));
        cachedService.overview(restricted, List.of(), false);
        cachedService.overview(restricted, List.of(), false);
        verify(repository, times(4)).execute(eq(Query.GRAPH_OVERVIEW), anyMap());

        // 수동 무효화 후 재조회
        cachedService.evictOverviewCache();
        cachedService.overview(
                ALL, List.of(com.jevra.server.dto.GraphNodeType.EMPLOYEE, com.jevra.server.dto.GraphNodeType.PROJECT), false);
        verify(repository, times(5)).execute(eq(Query.GRAPH_OVERVIEW), anyMap());

        // TTL 만료 후 재조회
        now.addAndGet(java.time.Duration.ofSeconds(60).toNanos());
        cachedService.overview(
                ALL, List.of(com.jevra.server.dto.GraphNodeType.EMPLOYEE, com.jevra.server.dto.GraphNodeType.PROJECT), false);
        verify(repository, times(6)).execute(eq(Query.GRAPH_OVERVIEW), anyMap());

        // 빈 타입 목록과 전체 타입 목록은 같은 캐시 키를 공유
        var emptyTypes = cachedService.overview(ALL, List.of(), false);
        var allTypes = cachedService.overview(ALL, List.of(com.jevra.server.dto.GraphNodeType.values()), false);
        assertThat(allTypes).isSameAs(emptyTypes);
        verify(repository, times(7)).execute(eq(Query.GRAPH_OVERVIEW), anyMap());
    }

    @Test
    void skipsCachingOverviewWhenEvictedDuringInFlightQuery() {
        var now = new java.util.concurrent.atomic.AtomicLong(1_000L);
        var cachedService = new GraphBrowseService(repository, java.time.Duration.ofSeconds(60), now::get);
        List<Map<String, Object>> stale = List.of(
                Map.of("id", "PROJECT:OLD", "type", "PROJECT", "label", "OLD", "degree", 1L));
        List<Map<String, Object>> fresh = List.of(
                Map.of("id", "PROJECT:NEW", "type", "PROJECT", "label", "NEW", "degree", 1L));

        when(repository.execute(eq(Query.GRAPH_OVERVIEW), anyMap()))
                .thenAnswer(inv -> {
                    // 조회 도중 경력 확정 동기화가 끝나 캐시가 무효화된 상황을 재현
                    cachedService.evictOverviewCache();
                    return stale;
                })
                .thenReturn(fresh);

        var first = cachedService.overview(ALL, List.of(), false);
        assertThat(first.nodes()).extracting(com.jevra.server.dto.GraphOverviewResponse.Node::id)
                .containsExactly("PROJECT:OLD");

        // 구 결과가 캐시에 저장되지 않았으므로 다음 조회는 Neo4j를 다시 읽고 최신 결과를 캐싱한다.
        var second = cachedService.overview(ALL, List.of(), false);
        var third = cachedService.overview(ALL, List.of(), false);
        assertThat(second.nodes()).extracting(com.jevra.server.dto.GraphOverviewResponse.Node::id)
                .containsExactly("PROJECT:NEW");
        assertThat(third).isSameAs(second);
        verify(repository, times(2)).execute(eq(Query.GRAPH_OVERVIEW), anyMap());
    }

    private void center() {
        when(repository.execute(Query.GRAPH_NODE, Map.of("nodeId", "V001")))
                .thenReturn(List.of(Map.of("node", node("EMPLOYEE:V001"))));
    }

    @SafeVarargs
    private void browseReturns(Map<String, Object>... rows) {
        when(repository.execute(eq(Query.GRAPH_BROWSE), anyMap())).thenReturn(List.of(rows));
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object>[] projects(int count) {
        return IntStream.range(0, count).mapToObj(i -> row("EMPLOYEE:V001", "PROJECT:P" + i, "PARTICIPATED_IN"))
                .toArray(Map[]::new);
    }

    private static Map<String, Object> row(String source, String target, String type) {
        return Map.of("source", node(source), "target", node(target), "relationshipType", type);
    }

    private static Map<String, Object> node(String id) {
        String[] parts = id.split(":");
        return Map.of("id", id, "type", parts[0], "label", id, "properties", Map.of("employeeId", parts[1]));
    }
}
