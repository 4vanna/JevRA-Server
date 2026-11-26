package com.jevra.server.dto;

import java.util.List;
import java.util.Map;

public record GraphNodeDetailResponse(
        GraphData.Node node,
        Map<String, Object> properties,
        List<Connection> connections
) {
    public record Connection(GraphData.Node node, String relationshipType, boolean outgoing) {}
}
