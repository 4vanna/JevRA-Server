package com.jevra.server.profile.dto;

/** 정규화 판정의 AI 추천 후보 항목. */
public record DecisionCandidateItem(
        String standardId,
        String name,
        Double probability
) {
}
