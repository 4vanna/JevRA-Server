package com.jevra.server.review.dto;

import com.jevra.server.profile.DecisionMethod;
import com.jevra.server.profile.DecisionStatus;
import java.math.BigDecimal;
import java.time.Instant;

/** 판정 변경 이력 단건 항목 ({@code GET /api/v1/decisions/{decisionId}/history}). */
public record DecisionHistoryItem(
        String decisionId,
        String previousDecisionId,
        DecisionStatus status,
        DecisionMethod method,
        String hrReason,
        String standardId,
        String standardName,
        BigDecimal confidence,
        Long actorUserId,
        String actorName,
        String reason,
        String approvedProjectId,
        String approvedClientKind,
        boolean isLatest,
        Instant createdAt
) {
}
