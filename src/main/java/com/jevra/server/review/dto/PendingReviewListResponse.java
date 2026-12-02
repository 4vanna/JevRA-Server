package com.jevra.server.review.dto;

import java.util.List;

/** 개별 검토 대기 목록 응답 ({@code GET /api/v1/reviews}). */
public record PendingReviewListResponse(
        List<PendingReviewItem> items,
        int page,
        int size,
        long totalElements
) {
}
