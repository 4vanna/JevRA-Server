package com.jevra.server.employee.dto;

import java.math.BigDecimal;
import java.util.List;

/** API-034: 권한 범위 내 직원 목록 조회 응답 DTO (#109, JEV-169). */
public record EmployeeListResponse(
        List<Item> items,
        int page,
        int size,
        long totalElements
) {

    public record Item(
            String employeeId,
            String name,
            String currentTeamId,
            String currentTeamName,
            BigDecimal totalYears,
            List<String> topSkills
    ) {
    }
}
