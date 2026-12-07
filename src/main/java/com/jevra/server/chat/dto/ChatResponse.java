package com.jevra.server.chat.dto;

import com.jevra.server.dto.GraphData;
import com.jevra.server.dto.GraphSearchResponse;
import java.util.List;
import java.util.Map;

/** 챗봇 응답. type으로 나뉜다. */
public sealed interface ChatResponse {
    String type();

    /**
     * 검색 결과.
     *
     * @param status       OK, PLANNED(지원 예정), NO_TEAM(단기 지원: 팀장이 아니거나 현재 팀원이 없음). OK가 아니면 message를 보여준다.
     * @param query        이해한 조건. 앱이 다음 질문의 history에 그대로 담아 보낸다.
     * @param resolved     질문 속 표현을 어떻게 이해했는지
     * @param results      사람 목록이면 적합도 순(기존 query 흐름은 fitLabel·reasons·unmet 포함)
     * @param compare      성장 점검(growth_check)이면 같은 기술 보유자와의 비교 자료, 아니면 null
     * @param distribution 역량 분포(skill_distribution)이면 기술·역할·도메인·고객사·직무·스킬셋 막대 집계, 아니면 null
     * @param names        응답에 등장한 표준 ID → 표준 이름 사전 (예: S001 → Java, C02 → SK텔레콤)
     * @param score        AI 에이전트 조건별 적합도·순위·산점도 축 정보, 없으면 null
     * @param unapplied    검색에 반영하지 못한 조건 목록({@code [{field, reason}]}), 없으면 null
     * @param evidence     원문 경력서·근거 노드 목록, 없으면 null
     * @param agent        에이전트 도구 실행 메타 정보(steps·repairs·problem 등), 없으면 null
     */
    record Answer(
            String type,
            GraphSearchResponse.Status status,
            String message,
            Map<String, Object> query,
            List<Map<String, Object>> resolved,
            List<Map<String, Object>> results,
            GraphData graph,
            Map<String, Object> compare,
            Map<String, Object> distribution,
            Map<String, String> names,
            Map<String, Object> score,
            List<Map<String, Object>> unapplied,
            List<Map<String, Object>> evidence,
            Map<String, Object> agent
    ) implements ChatResponse {
        public Answer(
                String type,
                GraphSearchResponse.Status status,
                String message,
                Map<String, Object> query,
                List<Map<String, Object>> resolved,
                List<Map<String, Object>> results,
                GraphData graph,
                Map<String, Object> compare,
                Map<String, Object> distribution,
                Map<String, String> names
        ) {
            this(type, status, message, query, resolved, results, graph, compare, distribution, names,
                    null, null, null, null);
        }
    }

    /** 되묻기. pending과 고른 보기는 앱이 다음 요청에 그대로 보낸다. */
    record Clarify(
            String type,
            String about,
            String question,
            List<Map<String, Object>> options,
            List<Map<String, Object>> resolved,
            Map<String, Object> pending
    ) implements ChatResponse {}

    /** 검색 없이 끝난 안내. */
    record Notice(String type, String reason, String message) implements ChatResponse {
        public static Notice of(String reason, String message) {
            return new Notice("notice", reason, message);
        }
    }
}
