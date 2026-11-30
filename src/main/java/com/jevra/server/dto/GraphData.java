package com.jevra.server.dto;

import java.util.List;

public record GraphData(List<Node> nodes, List<Edge> edges) {
    /** 화면에 한 번에 보여주는 노드 수. */
    public static final int MAX_NODES = 10;

    public static final GraphData EMPTY = new GraphData(List.of(), List.of());

    public record Node(String id, String type, String label) {}

    public record Edge(String source, String target, String type) {}
}

