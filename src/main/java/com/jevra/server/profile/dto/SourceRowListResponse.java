package com.jevra.server.profile.dto;

import java.util.List;

/** 파일별 원문 추출 행 목록 조회(API-023) 응답. */
public record SourceRowListResponse(
        String fileId,
        String employeeId,
        List<SourceRowItem> items,
        int page,
        int size,
        long totalElements
) {
}
