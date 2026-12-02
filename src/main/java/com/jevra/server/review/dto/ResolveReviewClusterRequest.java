package com.jevra.server.review.dto;

import com.jevra.server.review.HrReviewAction;

/** 묶음 일괄 확정·신규 등록·제외 요청 ({@code POST /api/v1/review-clusters/{clusterId}/resolve}). */
public record ResolveReviewClusterRequest(
        Integer expectedVersion,
        HrReviewAction action,
        String standardId,
        NewStandardEntityInput newEntity,
        String reason
) {
}
