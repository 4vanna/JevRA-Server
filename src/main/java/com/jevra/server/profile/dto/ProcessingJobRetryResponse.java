package com.jevra.server.profile.dto;

import com.jevra.server.profile.GraphSyncStatus;
import com.jevra.server.profile.ProcessingJobStatus;
import com.jevra.server.profile.ProfileFileStatus;
import java.time.Instant;

/** 경력 파일 재처리 요청(API-022, 202 Accepted) 응답. */
public record ProcessingJobRetryResponse(
        String jobId,
        String fileId,
        String employeeId,
        int attempt,
        int autoRetryCount,
        ProcessingJobStatus status,
        ProfileFileStatus fileStatus,
        GraphSyncStatus graphSyncStatus,
        Instant deadlineAt
) {
}
