package com.jevra.server.dto;

import java.util.List;

public record GraphData(List<Node> nodes, List<Edge> edges) {
    public static final GraphData EMPTY = new GraphData(List.of(), List.of());

    public record Node(String id, String type, String label) {}

    public record Edge(String source, String target, String type) {}
}

