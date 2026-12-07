package com.jevra.server.review.dto;

import com.jevra.server.profile.dto.DecisionCandidateItem;
import com.jevra.server.standard.StandardEntityType;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;

/** 개별 검토 대기 목록 단건 항목 ({@code GET /api/v1/reviews}). */
public record PendingReviewItem(
        String decisionId,
        String fileId,
        String employeeId,
        String reviewClusterId,
        StandardEntityType entityType,
        String rawText,
        String hrReason,
        BigDecimal confidence,
        List<DecisionCandidateItem> suggestions,
        String reason,
        Instant createdAt
) {
}
