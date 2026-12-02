package com.jevra.server.review.dto;

import com.jevra.server.standard.StandardEntityType;
import java.util.List;

/** 판정 변경 이력 응답 ({@code GET /api/v1/decisions/{decisionId}/history}). */
public record DecisionHistoryResponse(
        String decisionId,
        String fileId,
        String employeeId,
        StandardEntityType entityType,
        String rawText,
        List<DecisionHistoryItem> items
) {
}
