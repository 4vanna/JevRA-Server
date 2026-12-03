package com.jevra.server.profile.dto;

import com.jevra.server.profile.ProfileSubmissionStatus;
import java.time.Instant;

/** 팀장 보완 요청(API-059) 응답. */
public record TeamLeadRevisionResponse(
        String submissionId,
        ProfileSubmissionStatus status,
        String revisionReason,
        Instant reviewedAt
) {
}
