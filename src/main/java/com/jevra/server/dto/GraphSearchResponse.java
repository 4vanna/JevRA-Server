package com.jevra.server.dto;

import java.util.List;
import java.util.Map;

/**
 * @param status       OK, PLANNED(지원 예정), NO_TEAM(조회할 팀원이 없음)
 * @param message      화면에 보여줄 안내. OK이면 null
 * @param compare      성장 점검(growth_check)의 비교 자료. 다른 목적이면 null
 * @param distribution 역량 분포(skill_distribution)의 막대그래프 집계 자료. 다른 목적이면 null
 */
public record GraphSearchResponse(Status status, String message, List<Map<String, Object>> results, GraphData graph,
                                  Map<String, Object> compare, Map<String, Object> distribution) {

    public enum Status {
        OK,
        PLANNED,
        /** 단기 지원: 팀장이 아니거나 맡은 팀에 현재 팀원이 없다. */
        NO_TEAM
    }

    public static final String NOT_TEAM_LEAD = "단기 지원은 팀을 맡은 팀장만 조회할 수 있어요. 다른 조건으로 사람을 찾아 보세요.";
    public static final String NO_TEAM_MEMBERS = "지금 맡고 있는 팀에 현재 팀원이 없어요.";

    public static GraphSearchResponse of(List<Map<String, Object>> results, GraphData graph) {
        return new GraphSearchResponse(Status.OK, null, results, graph, null, null);
    }

    public static GraphSearchResponse compared(List<Map<String, Object>> results, Map<String, Object> compare) {
        return new GraphSearchResponse(Status.OK, null, results, GraphData.EMPTY, compare, null);
    }

    public static GraphSearchResponse distributed(List<Map<String, Object>> results,
                                                  Map<String, Object> distribution) {
        return new GraphSearchResponse(Status.OK, null, results, GraphData.EMPTY, null, distribution);
    }

    public static GraphSearchResponse noTeam(String message) {
        return new GraphSearchResponse(Status.NO_TEAM, message, List.of(), GraphData.EMPTY, null, null);
    }

    public static GraphSearchResponse planned() {
        return new GraphSearchResponse(Status.PLANNED, "아직 준비 중인 검색이에요. 조건에 맞는 사람 찾기나 프로젝트 조회를 이용해 주세요.",
                List.of(), GraphData.EMPTY, null, null);
    }
}
