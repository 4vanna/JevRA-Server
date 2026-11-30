package com.jevra.server.dto;

import java.util.Map;

/** @param neighborCounts 노드 종류별로 연결된 이웃 수 (예: PROJECT → 8) */
public record GraphNodeDetailResponse(
        String id,
        String type,
        String label,
        Map<String, Integer> neighborCounts,
        Map<String, Object> properties
) {}
