package com.jevra.server.review.dto;

import com.jevra.server.profile.GraphSyncStatus;
import java.time.Instant;

/** API-025: 경력 파일 Neo4j 그래프 반영 상태 조회 응답 DTO (#107, JEV-167). */
public record GraphSyncStatusResponse(
        String fileId,
        GraphSyncStatus status,
        Instant updatedAt,
        String errorMessage
) {
}
