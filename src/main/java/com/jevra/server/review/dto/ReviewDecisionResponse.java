package com.jevra.server.review.dto;

import com.jevra.server.profile.DecisionStatus;

/** 개별 판정 검토·정정·철회 응답 ({@code POST /api/v1/decisions/{decisionId}/reviews}). */
public record ReviewDecisionResponse(
        String decisionId,
        String previousDecisionId,
        DecisionStatus status,
        String standardId,
        String standardName,
        boolean officialRelationApproved,
        String approvedProjectId,
        String approvedClientKind,
        String aliasId,
        boolean fileCompleted,
        String catalogVersion
) {
}
