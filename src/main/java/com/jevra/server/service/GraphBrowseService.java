package com.jevra.server.service;

import com.jevra.server.dto.GraphData;
import com.jevra.server.dto.GraphNeighborsResponse;
import com.jevra.server.dto.GraphNodeDetailResponse;
import com.jevra.server.dto.GraphNodeType;
import com.jevra.server.dto.GraphOverviewResponse;
import com.jevra.server.dto.GraphRelationshipType;
import com.jevra.server.dto.GraphResponse;
import com.jevra.server.profile.ProfileAccessScope.Scope;
import com.jevra.server.profile.ProfileFileException;
import com.jevra.server.repository.GraphSearchRepository;
import com.jevra.server.repository.GraphSearchRepository.Query;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

/**
 * 그래프 탐색. 모든 조회는 로그인 사용자의 조회 범위({@link Scope}) 안의 직원만 보여준다.
 * 범위 밖 직원 노드를 직접 열면 403, 함께 딸려 나오는 노드라면 결과에서 뺀다.
 */
@Service
public class GraphBrowseService {
    private static final String EMPLOYEE_PREFIX = "EMPLOYEE:";

    private static final int MAX_OFFSET = 10_000;

    private final GraphSearchRepository repository;

    public GraphBrowseService(GraphSearchRepository repository) {
        this.repository = repository;
    }

    public GraphResponse browse(Scope scope, String centerNodeId, int depth, int limitNodes, int limitEdges,
                                List<GraphNodeType> nodeTypes) {
        var nodes = new LinkedHashMap<String, GraphData.Node>();
        var edges = new LinkedHashSet<GraphData.Edge>();
        boolean hasCenter = centerNodeId != null && !centerNodeId.isBlank();
        if (hasCenter) {
            GraphData.Node center = findNode(centerNodeId);
            if (center == null) {
                return new GraphResponse(false, List.of(), List.of());
            }
            requireVisible(scope, center);
            nodes.put(center.id(), center);
        }

        boolean truncated = false;
        // 중심이 없으면 시작점이 없으므로 한 번만 읽는다.
        for (int step = 0; step < (hasCenter ? depth : 1); step++) {
            int before = nodes.size();
            List<Map<String, Object>> rows = repository.execute(Query.GRAPH_BROWSE, scoped(scope, Map.of(
                    "nodeIds", List.copyOf(nodes.keySet()),
                    "nodeTypes", nodeTypes.stream().map(Enum::name).distinct().toList(),
                    // 한도를 넘는 것이 있는지 알 수 있게 하나 더 읽는다.
                    "rowLimit", limitEdges + 1)));
            for (var row : rows) {
                truncated |= !add(row, nodes, edges, limitNodes, limitEdges);
            }
            // 관계가 한도만큼 찼어도 남은 것이 있는지 모르면 한 번 더 읽어 truncated를 정한다.
            if (nodes.size() == before || (truncated && edges.size() >= limitEdges)) {
                break;
            }
        }
        return new GraphResponse(truncated, List.copyOf(nodes.values()), List.copyOf(edges));
    }

    /** @return 한도 때문에 넣지 못했으면 false */
    private static boolean add(Map<String, Object> row, Map<String, GraphData.Node> nodes,
                               LinkedHashSet<GraphData.Edge> edges, int limitNodes, int limitEdges) {
        GraphData.Node source = GraphData.Node.from(row.get("source"));
        GraphData.Node target = GraphData.Node.from(row.get("target"));
        if (source == null || target == null || !(row.get("relationshipType") instanceof String type)) {
            return true;
        }
        var edge = GraphData.Edge.of(source.id(), target.id(), type, true);
        if (edges.contains(edge)) {
            return true;
        }
        long added = Stream.of(source.id(), target.id()).distinct().filter(id -> !nodes.containsKey(id)).count();
        if (nodes.size() + added > limitNodes || edges.size() >= limitEdges) {
            return false;
        }
        nodes.putIfAbsent(source.id(), source);
        nodes.putIfAbsent(target.id(), target);
        edges.add(edge);
        return true;
    }

    public GraphOverviewResponse overview(Scope scope, List<GraphNodeType> nodeTypes, boolean includeIsolated) {
        List<String> types = nodeTypes.stream().map(Enum::name).distinct().toList();
        List<Map<String, Object>> rows = repository.execute(Query.GRAPH_OVERVIEW, scoped(scope, Map.of(
                "nodeTypes", types,
                "includeIsolated", includeIsolated)));
        var counts = new LinkedHashMap<String, Integer>();
        for (GraphNodeType type : GraphNodeType.values()) {
            if (types.isEmpty() || types.contains(type.name())) {
                counts.put(type.name(), 0);
            }
        }
        var nodes = new ArrayList<GraphOverviewResponse.Node>(rows.size());
        for (var row : rows) {
            if (row.get("id") instanceof String id && row.get("type") instanceof String type) {
                int degree = row.get("degree") instanceof Number number ? number.intValue() : 0;
                nodes.add(new GraphOverviewResponse.Node(id, type,
                        row.get("label") instanceof String label ? label : id, degree));
                counts.merge(type, 1, Integer::sum);
            }
        }
        return new GraphOverviewResponse(List.copyOf(nodes), counts);
    }

    public GraphNodeDetailResponse detail(Scope scope, String nodeId) {
        List<Map<String, Object>> rows = repository.execute(Query.GRAPH_NODE_DETAIL,
                scoped(scope, Map.of("nodeId", nodeId.strip())));
        Map<String, Object> row = rows.isEmpty() ? null : rows.get(0);
        GraphData.Node node = row == null ? null : GraphData.Node.from(row.get("node"));
        if (node == null) {
            throw notFound();
        }
        requireVisible(scope, node);
        var counts = new LinkedHashMap<String, Integer>();
        for (GraphNodeType type : GraphNodeType.values()) {
            counts.put(type.name(), 0);
        }
        if (row.get("neighborCounts") instanceof List<?> values) {
            for (Object value : values) {
                if (value instanceof Map<?, ?> count && count.get("type") instanceof String type
                        && count.get("count") instanceof Number number) {
                    counts.put(type, number.intValue());
                }
            }
        }
        return new GraphNodeDetailResponse(node.id(), node.type(), node.label(), counts, node.properties());
    }

    public GraphNeighborsResponse neighbors(Scope scope, String nodeId, String cursor, int limit,
                                            List<GraphRelationshipType> types) {
        int offset = offset(cursor);
        List<Map<String, Object>> rows = repository.execute(Query.GRAPH_NODE_NEIGHBORS, scoped(scope, Map.of(
                "nodeId", nodeId.strip(),
                "types", types.stream().map(Enum::name).distinct().toList(),
                "offset", offset,
                "limit", limit)));
        GraphData.Node root = rows.isEmpty() ? null : GraphData.Node.from(rows.get(0).get("node"));
        if (root == null) {
            throw notFound();
        }
        requireVisible(scope, root);
        Map<String, Object> row = rows.get(0);
        var nodes = new LinkedHashMap<String, GraphData.Node>();
        var edges = new ArrayList<GraphData.Edge>();
        if (row.get("connections") instanceof List<?> values) {
            for (Object value : values) {
                if (value instanceof Map<?, ?> connection
                        && connection.get("relationshipType") instanceof String type) {
                    GraphData.Node neighbor = GraphData.Node.from(connection.get("node"));
                    if (neighbor != null) {
                        nodes.putIfAbsent(neighbor.id(), neighbor);
                        edges.add(GraphData.Edge.of(root.id(), neighbor.id(), type,
                                Boolean.TRUE.equals(connection.get("outgoing"))));
                    }
                }
            }
        }
        int total = row.get("total") instanceof Number value ? value.intValue() : 0;
        int next = offset + limit;
        return new GraphNeighborsResponse(List.copyOf(nodes.values()), List.copyOf(edges),
                next < total ? String.valueOf(next) : null);
    }

    private GraphData.Node findNode(String nodeId) {
        List<Map<String, Object>> rows = repository.execute(Query.GRAPH_NODE, Map.of("nodeId", nodeId.strip()));
        return rows.isEmpty() ? null : GraphData.Node.from(rows.get(0).get("node"));
    }

    /** 조회 조건에 조회 범위를 붙인다. {@code employeeIds}가 null이면 전체 직원이라 Map.of를 쓸 수 없다. */
    private static Map<String, Object> scoped(Scope scope, Map<String, Object> parameters) {
        var scoped = new HashMap<String, Object>(parameters);
        scoped.put("employeeIds", scope.cypherEmployeeIds());
        return scoped;
    }

    /** 범위 밖 직원 노드를 직접 열면 403. 직원이 아닌 노드는 누구나 본다. */
    private static void requireVisible(Scope scope, GraphData.Node node) {
        if ("EMPLOYEE".equals(node.type()) && node.id().startsWith(EMPLOYEE_PREFIX)
                && !scope.allows(node.id().substring(EMPLOYEE_PREFIX.length()))) {
            throw ProfileFileException.forbidden("이 직원의 그래프를 볼 권한이 없습니다.");
        }
    }

    private static int offset(String cursor) {
        if (cursor == null || cursor.isBlank()) {
            return 0;
        }
        try {
            int offset = Integer.parseInt(cursor.strip());
            if (offset >= 0 && offset <= MAX_OFFSET) {
                return offset;
            }
        } catch (NumberFormatException e) {
            // 아래에서 같은 오류로 알린다.
        }
        throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "cursor is invalid");
    }

    private static ResponseStatusException notFound() {
        return new ResponseStatusException(HttpStatus.NOT_FOUND, "Graph node not found");
    }
}
