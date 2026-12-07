package com.jevra.server.profile.dto;

import java.util.List;

/** HR 전체 판정 이력 목록 조회(API-065, #83) 페이지 응답. */
public record HrDecisionListResponse(
        List<DecisionItem> items,
        int page,
        int size,
        long totalElements
) {
}
