package com.jevra.server.review.dto;

import com.jevra.server.profile.GraphSyncStatus;

/** API-026: 경력 파일 Neo4j 그래프 반영 실패 단독 재시도 응답 DTO (#107, JEV-167). */
public record GraphSyncRetryResponse(
        String fileId,
        GraphSyncStatus status
) {
}
