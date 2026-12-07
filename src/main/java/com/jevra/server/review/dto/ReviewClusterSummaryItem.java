package com.jevra.server.review.dto;

import com.jevra.server.profile.ReviewClusterStatus;
import com.jevra.server.profile.dto.DecisionCandidateItem;
import com.jevra.server.standard.StandardEntityType;
import java.time.Instant;
import java.util.List;

/** 묶음 검토 목록 단건 항목 (API-027). */
public record ReviewClusterSummaryItem(
        String clusterId,
        StandardEntityType entityType,
        String clusterKey,
        String representativeText,
        int mentionCount,
        int employeeCount,
        ReviewClusterStatus status,
        String resolvedStandardId,
        String resolvedStandardName,
        int version,
        Instant resolvedAt,
        List<DecisionCandidateItem> topSuggestions
) {
}
