package com.jevra.server.service;

import com.jevra.server.dto.GraphData;
import com.jevra.server.dto.GraphNodeDetailResponse;
import com.jevra.server.dto.GraphRelationshipType;
import com.jevra.server.repository.GraphSearchRepository;
import com.jevra.server.repository.GraphSearchRepository.Query;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

@Service
public class GraphBrowseService {
    private final GraphSearchRepository repository;

    public GraphBrowseService(GraphSearchRepository repository) {
        this.repository = repository;
    }

    public GraphData browse(String nodeId, int limit) {
        List<Map<String, Object>> rows = repository.execute(Query.GRAPH_BROWSE, Map.of(
                "nodeId", nodeId == null ? "" : nodeId.strip(),
                "limit", limit));
        var nodes = new LinkedHashMap<String, GraphData.Node>();
        var edges = new LinkedHashSet<GraphData.Edge>();
        for (var row : rows) {
            GraphData.Node source = node(row.get("source"));
            GraphData.Node target = node(row.get("target"));
            if (source == null || target == null || !(row.get("relationshipType") instanceof String type)) {
                continue;
            }
            long added = List.of(source.id(), target.id()).stream().distinct()
                    .filter(id -> !nodes.containsKey(id)).count();
            if (nodes.size() + added > limit) {
                continue;
            }
            nodes.putIfAbsent(source.id(), source);
            nodes.putIfAbsent(target.id(), target);
            boolean outgoing = Boolean.TRUE.equals(row.get("outgoing"));
            edges.add(outgoing
                    ? new GraphData.Edge(source.id(), target.id(), type)
                    : new GraphData.Edge(target.id(), source.id(), type));
        }
        return new GraphData(List.copyOf(nodes.values()), List.copyOf(edges));
    }

    /** @param types 펼칠 관계 종류. 비어 있으면 전부 */
    public GraphNodeDetailResponse detail(String nodeId, List<GraphRelationshipType> types, int offset, int limit) {
        List<Map<String, Object>> rows = repository.execute(Query.GRAPH_NODE_DETAIL, Map.of(
                "nodeId", nodeId.strip(),
                "types", types.stream().map(Enum::name).distinct().toList(),
                "offset", offset,
                "limit", limit));
        if (rows.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Graph node not found");
        }
        Map<String, Object> row = rows.get(0);
        GraphData.Node root = node(row.get("node"));
        if (root == null) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Graph node not found");
        }
        @SuppressWarnings("unchecked")
        Map<String, Object> properties = row.get("properties") instanceof Map<?, ?> value
                ? (Map<String, Object>) value : Map.of();
        var connections = new java.util.ArrayList<GraphNodeDetailResponse.Connection>();
        if (row.get("connections") instanceof List<?> values) {
            for (Object value : values) {
                if (!(value instanceof Map<?, ?> connection)) {
                    continue;
                }
                GraphData.Node neighbor = node(connection.get("node"));
                Object relationshipType = connection.get("relationshipType");
                if (neighbor != null && relationshipType instanceof String type) {
                    connections.add(new GraphNodeDetailResponse.Connection(
                            neighbor, type, Boolean.TRUE.equals(connection.get("outgoing"))));
                }
            }
        }
        int total = row.get("total") instanceof Number value ? value.intValue() : connections.size();
        return new GraphNodeDetailResponse(root, properties, List.copyOf(connections), total,
                offset + connections.size() < total);
    }

    private static GraphData.Node node(Object value) {
        if (!(value instanceof Map<?, ?> data)) {
            return null;
        }
        Object id = data.get("id");
        Object type = data.get("type");
        if (!(id instanceof String nodeId) || !(type instanceof String nodeType)) {
            return null;
        }
        return new GraphData.Node(nodeId, nodeType, data.get("label") instanceof String label ? label : nodeId);
    }
}
