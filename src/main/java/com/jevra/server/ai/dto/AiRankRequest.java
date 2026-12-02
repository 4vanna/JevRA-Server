package com.jevra.server.ai.dto;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;

/**
 * 후보 랭킹 요청.
 *
 * @param query      챗봇이 돌려준 검색 조건 그대로
 * @param candidates 조회 결과 순서 그대로
 */
public record AiRankRequest(
        String question,
        LocalDate askedAt,
        Map<String, Object> query,
        List<Candidate> candidates
) {
    /** 후보 근거. 값은 모두 표준 ID이고, 모르는 값은 null 또는 빈 목록이다. */
    public record Candidate(
            String employeeId,
            Double careerYears,
            String availableFrom,
            List<String> jobIds,
            List<String> skillsetIds,
            List<String> memberSkillIds,
            List<Project> projects
    ) {}

    /** 본인 참여 기간은 YYYY-MM. */
    public record Project(String projectId, List<String> roleIds, List<String> skillIds, String start, String end) {}
}
