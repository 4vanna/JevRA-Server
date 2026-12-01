package com.jevra.server.dto;

import java.util.List;
import java.util.Map;

/**
 * @param status  OK 또는 PLANNED(지원 예정)
 * @param message 화면에 보여줄 안내. OK이면 null
 */
public record GraphSearchResponse(Status status, String message, List<Map<String, Object>> results, GraphData graph) {

    public enum Status {
        OK,
        PLANNED
    }

    public static GraphSearchResponse of(List<Map<String, Object>> results, GraphData graph) {
        return new GraphSearchResponse(Status.OK, null, results, graph);
    }

    public static GraphSearchResponse planned() {
        return new GraphSearchResponse(Status.PLANNED, "아직 준비 중인 검색이에요. 조건에 맞는 사람 찾기나 프로젝트 조회를 이용해 주세요.",
                List.of(), GraphData.EMPTY);
    }
}
