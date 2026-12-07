package com.jevra.server.profile.dto;

import com.jevra.server.profile.GraphSyncStatus;
import com.jevra.server.profile.ProfileFileStatus;
import java.time.Instant;

/** 경력 파일 단건 상태 조회(API-020, 폴링) 응답. */
public record ProfileFileDetailResponse(
        String fileId,
        String submissionId,
        String employeeId,
        String fileName,
        int version,
        ProfileFileStatus status,
        boolean isActive,
        String latestJobId,
        int autoRetryCount,
        Instant uploadedAt,
        Instant approvedAt,
        DecisionSummary summary,
        GraphSyncInfo graphSync,
        FailureInfo failure
) {
    public record DecisionSummary(
            long autoConfirmed,
            long reviewRequired,
            long hrConfirmed,
            long excluded
    ) {
        public static DecisionSummary empty() {
            return new DecisionSummary(0, 0, 0, 0);
        }
    }

    public record GraphSyncInfo(
            GraphSyncStatus status,
            Instant updatedAt
    ) {
    }

    public record FailureInfo(
            String stage,
            String code,
            String message,
            Boolean retryable
    ) {
    }
}
