package com.jevra.server.profile.dto;

import java.util.Map;

/** 파일별 원문 추출 행 목록 항목(API-023). */
public record SourceRowItem(
        String sourceRowId,
        String fileId,
        String employeeId,
        int line,
        String section,
        String subsection,
        Map<String, Object> cells,
        long decisionCount,
        long pendingReviewCount
) {
}
