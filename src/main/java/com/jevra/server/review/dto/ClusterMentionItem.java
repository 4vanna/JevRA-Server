package com.jevra.server.review.dto;

import com.jevra.server.profile.DecisionStatus;
import com.jevra.server.profile.dto.DecisionCandidateItem;
import java.math.BigDecimal;
import java.util.List;
import java.util.Map;

/** 묶음 검토 상세에 포함되는 개별 멘션·원문 행 항목 (API-028). */
public record ClusterMentionItem(
        String decisionId,
        String fileId,
        String employeeId,
        String sourceRowId,
        int line,
        String section,
        String subsection,
        String sourceField,
        String rawText,
        DecisionStatus status,
        String hrReason,
        String standardId,
        String standardName,
        BigDecimal confidence,
        String reason,
        String evidenceSentence,
        Map<String, Object> sourceRowCells,
        List<DecisionCandidateItem> suggestions
) {
}
