package com.jevra.server.review.dto;

import com.jevra.server.profile.ReviewClusterStatus;
import java.util.List;

/** 묶음 일괄 처리 응답 ({@code POST /api/v1/review-clusters/{clusterId}/resolve}). */
public record ResolveReviewClusterResponse(
        String clusterId,
        ReviewClusterStatus status,
        String resolvedStandardId,
        String resolvedStandardName,
        int version,
        int updatedDecisionCount,
        String aliasId,
        List<String> completedFileIds,
        String catalogVersion
) {
}
