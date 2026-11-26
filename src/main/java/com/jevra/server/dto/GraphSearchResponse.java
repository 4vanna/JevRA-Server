package com.jevra.server.dto;

import java.util.List;
import java.util.Map;

public record GraphSearchResponse(List<Map<String, Object>> results, GraphData graph) {}

