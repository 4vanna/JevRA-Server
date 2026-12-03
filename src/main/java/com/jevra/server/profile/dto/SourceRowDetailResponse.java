package com.jevra.server.profile.dto;

import java.util.Map;

/** API-041: 원본 파일 특정 행 전체 셀 조회 응답 DTO (#110, JEV-170). */
public record SourceRowDetailResponse(
        String sourceRowId,
        String fileId,
        String employeeId,
        int line,
        String section,
        String subsection,
        Map<String, Object> cells
) {
}
