package com.jevra.server.profile.dto;

import java.util.List;

/** 파일별 정규화 판정 목록 조회(API-024) 응답. */
public record DecisionListResponse(
        String fileId,
        String employeeId,
        List<DecisionItem> items,
        int page,
        int size,
        long totalElements
) {
}
