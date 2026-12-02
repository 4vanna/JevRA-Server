package com.jevra.server.profile.dto;

import com.jevra.server.profile.ProfileSubmissionStatus;
import java.time.Instant;

/** API-054 ({@code POST /api/v1/profile-submissions}) 응답 DTO (201 Created). */
public record ProfileSubmissionCreateResponse(
        String submissionId,
        String employeeId,
        String previousSubmissionId,
        ProfileSubmissionStatus status,
        String sha256,
        Instant submittedAt
) {
}
