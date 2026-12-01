package com.jevra.server.dto;

import java.util.List;

/** @param truncated 조회 한도 때문에 그래프의 일부만 반환했는지 여부 */
public record GraphResponse(boolean truncated, List<GraphData.Node> nodes, List<GraphData.Edge> edges) {}
