package com.jevra.server.dto;

import java.util.List;
import java.util.Map;

/**
 * 인재 분석 첫 화면의 점 구름. 노드 수 제한이 없고 관계는 담지 않는다.
 *
 * @param nodes        연결 많은 순(같으면 id 순)
 * @param countsByType 노드 종류별 개수 (예: EMPLOYEE → 200). 조회한 종류는 0개여도 담는다.
 */
public record GraphOverviewResponse(List<Node> nodes, Map<String, Integer> countsByType) {

    /**
     * @param id     노드 종류와 ID (예: EMPLOYEE:V069). 다른 그래프 API의 노드 id와 같다.
     * @param degree 연결된 서로 다른 이웃 노드 수
     */
    public record Node(String id, String type, String label, int degree) {}
}
