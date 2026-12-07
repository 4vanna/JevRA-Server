package com.jevra.server.review.dto;

import com.jevra.server.profile.ReviewClusterStatus;
import com.jevra.server.profile.dto.DecisionCandidateItem;
import com.jevra.server.standard.StandardEntityType;
import java.time.Instant;
import java.util.List;

/** 묶음 검토 상세 조회 응답 (API-028). */
public record ReviewClusterDetailResponse(
        String clusterId,
        StandardEntityType entityType,
        String clusterKey,
        String representativeText,
        int mentionCount,
        int employeeCount,
        ReviewClusterStatus status,
        String resolvedStandardId,
        String resolvedStandardName,
        Long resolvedByUserId,
        String resolvedByName,
        Instant resolvedAt,
        int version,
        List<DecisionCandidateItem> suggestions,
        List<String> fileIds,
        List<ClusterMentionItem> mentions
) {
}
