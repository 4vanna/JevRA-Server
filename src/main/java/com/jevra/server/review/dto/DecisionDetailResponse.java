package com.jevra.server.review.dto;

import com.jevra.server.profile.DecisionMethod;
import com.jevra.server.profile.DecisionStatus;
import com.jevra.server.profile.dto.DecisionCandidateItem;
import com.jevra.server.standard.StandardEntityType;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Map;

/** 개별 판정 상세 조회 응답 ({@code GET /api/v1/decisions/{decisionId}}). */
public record DecisionDetailResponse(
        String decisionId,
        String jobId,
        String fileId,
        String employeeId,
        String reviewClusterId,
        String mentionId,
        String sourceField,
        Integer fragmentIndex,
        String rawText,
        StandardEntityType entityType,
        String standardId,
        String standardName,
        DecisionStatus status,
        String hrReason,
        DecisionMethod method,
        BigDecimal confidence,
        String initialModelDecision,
        String modelVersion,
        List<DecisionCandidateItem> suggestions,
        String evidenceSentence,
        String reason,
        Long actorUserId,
        String actorUserName,
        String previousDecisionId,
        boolean isLatest,
        String approvedProjectId,
        String approvedClientKind,
        Instant createdAt,
        SourceRowContext sourceRow
) {
    public record SourceRowContext(
            String sourceRowId,
            int line,
            String section,
            String subsection,
            Map<String, Object> cells
    ) {
    }
}
