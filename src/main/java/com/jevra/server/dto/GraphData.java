package com.jevra.server.dto;

import java.util.List;
import java.util.Map;

public record GraphData(List<Node> nodes, List<Edge> edges) {
    /** 화면에 한 번에 보여주는 노드 수. */
    public static final int MAX_NODES = 10;

    public static final GraphData EMPTY = new GraphData(List.of(), List.of());

    /** @param id 노드 종류와 ID (예: EMPLOYEE:V069) */
    public record Node(String id, String type, String label, Map<String, Object> properties) {

        /** 조회 쿼리가 돌려준 노드. id나 type이 없으면 null */
        public static Node from(Object value) {
            if (!(value instanceof Map<?, ?> data)
                    || !(data.get("id") instanceof String id) || !(data.get("type") instanceof String type)) {
                return null;
            }
            @SuppressWarnings("unchecked")
            Map<String, Object> properties = data.get("properties") instanceof Map<?, ?> map
                    ? (Map<String, Object>) map : Map.of();
            return new Node(id, type, data.get("label") instanceof String label ? label : id, properties);
        }
    }

    /** @param id 같은 두 노드의 같은 관계는 항상 같은 값 */
    public record Edge(String id, String type, String source, String target) {

        public static Edge of(String from, String to, String type, boolean outgoing) {
            String source = outgoing ? from : to;
            String target = outgoing ? to : from;
            return new Edge(source + "-" + type + "-" + target, type, source, target);
        }
    }
}
