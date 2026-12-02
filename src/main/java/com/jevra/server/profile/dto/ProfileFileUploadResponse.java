package com.jevra.server.profile.dto;

import com.jevra.server.profile.GraphSyncStatus;
import com.jevra.server.profile.ProfileFileStatus;
import java.time.Instant;

/** 경력 Markdown 업로드(API-017) 접수 응답 (202 Accepted). */
public record ProfileFileUploadResponse(
        String fileId,
        String employeeId,
        int version,
        ProfileFileStatus status,
        boolean isActive,
        String latestJobId,
        GraphSyncStatus graphSyncStatus,
        int autoRetryCount,
        Instant uploadedAt
) {
}
