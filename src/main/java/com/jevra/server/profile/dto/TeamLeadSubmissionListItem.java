package com.jevra.server.profile.dto;

import com.jevra.server.profile.ProfileSubmissionStatus;
import java.time.Instant;

/** 팀장 검토 제출 목록 조회(API-057) 단건 항목. */
public record TeamLeadSubmissionListItem(
        String submissionId,
        String employeeId,
        String employeeName,
        String teamName,
        ProfileSubmissionStatus status,
        boolean isNewProfile,
        Instant submittedAt,
        Instant reviewedAt
) {
}
