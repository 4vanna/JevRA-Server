package com.jevra.server.profile.dto;

import com.jevra.server.profile.GraphSyncStatus;
import com.jevra.server.profile.ProfileFileStatus;
import com.jevra.server.profile.ProfileReflectionStatus;
import com.jevra.server.profile.ProfileSubmissionStatus;
import java.time.Instant;

/** API-056 ({@code GET /api/v1/profile-submissions/{submissionId}}) 본인 제출 상세 응답 DTO. */
public record ProfileSubmissionDetailResponse(
        String submissionId,
        String employeeId,
        String previousSubmissionId,
        ProfileSubmissionStatus status,
        String revisionReason,
        String levelGrantReason,
        Instant submittedAt,
        Instant approvedAt,
        String fileId,
        ProfileReflectionStatus reflectionStatus,
        String sha256,
        String markdown,
        ProfileFileStatus fileStatus,
        GraphSyncStatus graphSyncStatus,
        Instant reviewedAt,
        String reviewedByName
) {
}
