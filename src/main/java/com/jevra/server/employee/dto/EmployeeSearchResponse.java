package com.jevra.server.employee.dto;

import java.util.List;
import java.util.Map;

/**
 * AI 에이전트용 RDB 직원 검색 응답 DTO (#143, JEV-206).
 * items는 {@link EmployeeDetailResponse}와 동일한 모양으로, 사번 순 전원(페이지 없음)을 반환한다.
 */
public record EmployeeSearchResponse(
        List<EmployeeDetailResponse> items,
        Applied applied,
        List<Unapplied> unapplied,
        List<String> notes
) {

    public record Applied(
            Map<String, Object> filters,
            Map<String, Object> target
    ) {
    }

    public record Unapplied(
            String field,
            String reason
    ) {
    }
}
