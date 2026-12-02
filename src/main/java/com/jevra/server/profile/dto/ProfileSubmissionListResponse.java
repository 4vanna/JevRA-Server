package com.jevra.server.profile.dto;

import java.util.List;

/** API-055 ({@code GET /api/v1/profile-submissions/me}) 목록 응답 DTO. */
public record ProfileSubmissionListResponse(
        List<ProfileSubmissionListItem> items,
        int page,
        int size,
        long totalElements
) {
}
