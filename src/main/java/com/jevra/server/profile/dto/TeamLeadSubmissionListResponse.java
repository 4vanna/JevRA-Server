package com.jevra.server.profile.dto;

import java.util.List;

/** 팀장 검토 제출 목록 조회(API-057) 페이지 응답. */
public record TeamLeadSubmissionListResponse(
        List<TeamLeadSubmissionListItem> items,
        int page,
        int size,
        long totalElements
) {
}
