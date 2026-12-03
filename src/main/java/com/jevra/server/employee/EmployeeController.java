package com.jevra.server.employee;

import com.jevra.server.employee.dto.EmployeeAvailabilityResponse;
import com.jevra.server.employee.dto.EmployeeDetailResponse;
import com.jevra.server.employee.dto.EmployeeListResponse;
import java.util.List;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 직원 목록(API-034), 직원 통합 프로필 상세 모달(API-035), PM 투입 가능 여부 조회(API-036) API (#109, JEV-169).
 */
@RestController
@RequestMapping("/api/v1")
public class EmployeeController {

    private final EmployeeQueryService employeeQueryService;

    public EmployeeController(EmployeeQueryService employeeQueryService) {
        this.employeeQueryService = employeeQueryService;
    }

    /** API-034: 권한 범위 내 직원 목록 조회. */
    @GetMapping("/employees")
    public EmployeeListResponse listEmployees(
            @AuthenticationPrincipal Jwt jwt,
            @RequestParam(required = false) String q,
            @RequestParam(required = false) String teamId,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size
    ) {
        return employeeQueryService.listEmployees(jwt, q, teamId, page, size);
    }

    /** API-035: 직원 통합 프로필 상세 모달 조회 (확정 경력 + 검토 중 항목). */
    @GetMapping("/employees/{employeeId}")
    public EmployeeDetailResponse getEmployeeDetail(
            @AuthenticationPrincipal Jwt jwt,
            @PathVariable String employeeId
    ) {
        return employeeQueryService.getEmployeeDetail(jwt, employeeId);
    }

    /** API-036: PM 투입 가능 여부 조회 (participation 기간 비교 + 기술 합집합 필터). */
    @GetMapping("/availability/employees")
    public EmployeeAvailabilityResponse getAvailability(
            @AuthenticationPrincipal Jwt jwt,
            @RequestParam(required = false) String startDate,
            @RequestParam(required = false) String endDate,
            @RequestParam(required = false) String startMonth,
            @RequestParam(required = false) String endMonth,
            @RequestParam(required = false) List<String> skillIds,
            @RequestParam(required = false) String teamId,
            @RequestParam(required = false) String status,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size
    ) {
        return employeeQueryService.getAvailability(
                jwt, startDate, endDate, startMonth, endMonth, skillIds, teamId, status, page, size
        );
    }
}
