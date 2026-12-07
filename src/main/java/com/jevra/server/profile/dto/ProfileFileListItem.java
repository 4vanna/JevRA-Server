package com.jevra.server.profile.dto;

import com.jevra.server.profile.GraphSyncStatus;
import com.jevra.server.profile.ProfileFileStatus;
import java.time.Instant;

/** 경력 파일 목록 조회(API-019) 단건 항목. */
public record ProfileFileListItem(
        String fileId,
        String submissionId,
        String employeeId,
        String fileName,
        int version,
        ProfileFileStatus status,
        boolean isActive,
        String latestJobId,
        GraphSyncStatus graphSyncStatus,
        int autoRetryCount,
        Instant uploadedAt,
        Instant approvedAt
) {
}
