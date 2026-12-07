package com.jevra.server.profile.dto;

import com.jevra.server.profile.ProfileFileStatus;
import com.jevra.server.profile.ProfileSubmissionStatus;
import java.time.Instant;

/** 팀장 HR 전송 승인(API-060) 202 Accepted 응답. */
public record TeamLeadApproveResponse(
        String submissionId,
        ProfileSubmissionStatus status,
        Instant approvedAt,
        String levelGrantReason,
        String fileId,
        String latestJobId,
        ProfileFileStatus fileStatus
) {
}
