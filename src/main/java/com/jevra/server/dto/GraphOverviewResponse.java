package com.jevra.server.dto;

import com.fasterxml.jackson.annotation.JsonInclude;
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
     * @param id       노드 종류와 ID (예: EMPLOYEE:V069). 다른 그래프 API의 노드 id와 같다.
     * @param degree   연결된 서로 다른 이웃 노드 수
     * @param m        직원 산점도 대표 지표 (EMPLOYEE 전용, 그 외 생략)
     * @param ssIds    보유 스킬셋 ID 목록 (EMPLOYEE 전용)
     * @param ssLevels 스킬셋별 숙련도 1~5 (ssIds와 같은 순서, EMPLOYEE 전용)
     * @param ssYears  스킬셋별 직무 경력(년, 소수 1자리, 모르면 null, ssIds와 같은 순서, EMPLOYEE 전용)
     * @param pfIds    보유기술 ID 목록 (EMPLOYEE 전용)
     * @param pfLevels 보유기술별 숙련도 1~3 (pfIds와 같은 순서, EMPLOYEE 전용)
     * @param parts    프로젝트 참여 요약 목록 (EMPLOYEE 전용)
     */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record Node(
            String id,
            String type,
            String label,
            int degree,
            Metrics m,
            List<String> ssIds,
            List<Integer> ssLevels,
            List<Double> ssYears,
            List<String> pfIds,
            List<Integer> pfLevels,
            List<Participation> parts
    ) {
        public Node(String id, String type, String label, int degree) {
            this(id, type, label, degree, null, null, null, null, null, null, null);
        }
    }

    /**
     * 직원 산점도 대표 지표.
     *
     * @param level  주력 스킬셋 숙련도 (직무 경력이 가장 긴 스킬셋, 없으면 null)
     * @param years  주력 스킬셋 직무 경력(년, 소수 1자리, 없으면 null)
     * @param skill  보유기술 숙련도(1~3) 평균 (소수 2자리, 없으면 null)
     * @param career 총 경력(년, 없으면 null)
     */
    public record Metrics(Integer level, Double years, Double skill, Double career) {}

    /**
     * 직원의 프로젝트 참여 요약.
     *
     * @param p        프로젝트 ID
     * @param skillIds 해당 참여에서 사용한 기술 ID 목록
     * @param start    참여 시작일 (YYYY-MM-DD, 없으면 null)
     * @param end      참여 종료일 (YYYY-MM-DD, 없으면 null)
     */
    public record Participation(String p, List<String> skillIds, String start, String end) {}
}
