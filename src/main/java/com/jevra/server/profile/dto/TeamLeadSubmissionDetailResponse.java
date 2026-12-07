package com.jevra.server.profile.dto;

import com.jevra.server.profile.ProfileSubmissionStatus;
import java.time.Instant;

/** 팀장 검토 제출 상세 조회(API-058) 응답. */
public record TeamLeadSubmissionDetailResponse(
        String submissionId,
        String employeeId,
        String employeeName,
        String teamName,
        ProfileSubmissionStatus status,
        String revisionReason,
        String levelGrantReason,
        Instant submittedAt,
        Instant reviewedAt,
        String submittedMarkdown,
        String approvedMarkdown,
        String approvedFileId
) {
}
