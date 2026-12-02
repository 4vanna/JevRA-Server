package com.jevra.server.profile.dto;

import java.util.List;

/** 경력 파일 목록 조회(API-019) 페이지 응답. */
public record ProfileFileListResponse(
        List<ProfileFileListItem> items,
        int page,
        int size,
        long totalElements
) {
}
