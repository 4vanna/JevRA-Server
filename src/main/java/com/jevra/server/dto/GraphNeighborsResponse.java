package com.jevra.server.dto;

import java.util.List;

/** @param nextCursor 다음 결과를 조회할 때 보내는 값. 마지막이면 null */
public record GraphNeighborsResponse(
        List<GraphData.Node> nodes,
        List<GraphData.Edge> edges,
        String nextCursor
) {}
