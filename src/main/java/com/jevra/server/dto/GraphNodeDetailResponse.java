package com.jevra.server.dto;

import java.util.List;
import java.util.Map;

/**
 * @param total 고른 관계 종류로 연결된 전체 수
 * @param hasMore 아직 보여주지 않은 연결이 더 있는지
 */
public record GraphNodeDetailResponse(
        GraphData.Node node,
        Map<String, Object> properties,
        List<Connection> connections,
        int total,
        boolean hasMore
) {
    public record Connection(GraphData.Node node, String relationshipType, boolean outgoing) {}
}
