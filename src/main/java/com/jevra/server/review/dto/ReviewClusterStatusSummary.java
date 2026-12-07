package com.jevra.server.review.dto;

/** 묶음 검토 상태별 건수 요약 (API-027). */
public record ReviewClusterStatusSummary(
        long pending,
        long confirmed,
        long excluded,
        long total
) {
}
