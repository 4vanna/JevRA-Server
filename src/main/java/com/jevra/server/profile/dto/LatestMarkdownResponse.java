package com.jevra.server.profile.dto;

import com.jevra.server.profile.LatestMarkdownSource;
import com.jevra.server.profile.ProfileSubmissionStatus;
import java.time.Instant;

/** API-053 ({@code GET /api/v1/profiles/me/latest-markdown}) 응답 DTO. */
public record LatestMarkdownResponse(
        String employeeId,
        LatestMarkdownSource source,
        String submissionId,
        ProfileSubmissionStatus submissionStatus,
        String fileId,
        String sha256,
        String markdown,
        Instant updatedAt
) {
}
