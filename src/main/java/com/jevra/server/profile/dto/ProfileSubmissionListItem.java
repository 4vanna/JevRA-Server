package com.jevra.server.profile.dto;

import com.jevra.server.profile.ProfileReflectionStatus;
import com.jevra.server.profile.ProfileSubmissionStatus;
import java.time.Instant;

/** API-055 ({@code GET /api/v1/profile-submissions/me}) 목록 항목 DTO. */
public record ProfileSubmissionListItem(
        String submissionId,
        ProfileSubmissionStatus status,
        String revisionReason,
        String levelGrantReason,
        Instant submittedAt,
        Instant approvedAt,
        String fileId,
        ProfileReflectionStatus reflectionStatus
) {
}
