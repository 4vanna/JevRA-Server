package com.jevra.server.review.dto;

import java.util.List;

/** 묶음 검토 목록 응답 (API-027). */
public record ReviewClusterListResponse(
        List<ReviewClusterSummaryItem> items,
        ReviewClusterStatusSummary summary,
        int page,
        int size,
        long totalElements
) {
}
