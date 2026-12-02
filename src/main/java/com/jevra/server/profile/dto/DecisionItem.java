package com.jevra.server.profile.dto;

import com.jevra.server.profile.DecisionMethod;
import com.jevra.server.profile.DecisionStatus;
import com.jevra.server.standard.StandardEntityType;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;

/** 정규화 판정 단건 항목(API-024 파일별 판정 조회 및 API-065 HR 전체 판정 조회 공용). */
public record DecisionItem(
        String decisionId,
        String jobId,
        String fileId,
        String employeeId,
        String sourceRowId,
        int line,
        String section,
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
        String modelVersion,
        List<DecisionCandidateItem> suggestions,
        String evidenceSentence,
        String reason,
        Long actorUserId,
        String actorUserName,
        String previousDecisionId,
        boolean isLatest,
        Instant createdAt
) {
}
