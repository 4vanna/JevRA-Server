package com.jevra.server.employee;

import com.jevra.server.employee.dto.EmployeeAvailabilityResponse;
import com.jevra.server.employee.dto.EmployeeDetailResponse;
import com.jevra.server.employee.dto.EmployeeHoldersResponse;
import com.jevra.server.employee.dto.EmployeeListResponse;
import com.jevra.server.employee.dto.EmployeeSearchResponse;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.util.List;
import java.util.Map;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 직원 목록(API-034), 직원 통합 프로필 상세 모달(API-035), PM 투입 가능 여부 조회(API-036),
 * AI 에이전트용 직원 검색·보유자 목록(#143, JEV-206) API.
 */
@Tag(name = "03. 직원 조회 및 투입 가능성", description = "권한 범위 내 직원 목록, 통합 프로필 상세, PM 투입 가능 여부 조회")
@RestController
@RequestMapping("/api/v1")
public class EmployeeController {

    private final EmployeeQueryService employeeQueryService;
    private final EmployeeSearchService employeeSearchService;

    public EmployeeController(
            EmployeeQueryService employeeQueryService,
            EmployeeSearchService employeeSearchService
    ) {
        this.employeeQueryService = employeeQueryService;
        this.employeeSearchService = employeeSearchService;
    }

    /** API-034: 권한 범위 내 직원 목록 조회. */
    @Operation(
            summary = "직원 목록 조회 (API-034)",
            description = "[역할별 조회 범위] HR·PM은 전사, 팀장은 담당 팀원·본인, 구성원은 본인 범위 내에서 직원을 검색·조회합니다."
    )
    @GetMapping("/employees")
    public EmployeeListResponse listEmployees(
            @AuthenticationPrincipal Jwt jwt,
            @Parameter(description = "이름·사번 등 검색어") @RequestParam(required = false) String q,
            @Parameter(description = "소속 팀 ID 필터") @RequestParam(required = false) String teamId,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size
    ) {
        return employeeQueryService.listEmployees(jwt, q, teamId, page, size);
    }

    /** AI 에이전트용 RDB 직원 검색 (#143, JEV-206). 권한 범위 내 조건 일치 전원(상세 응답, 페이지 없음) 반환. */
    @PostMapping("/employees/search")
    public EmployeeSearchResponse searchEmployees(
            @AuthenticationPrincipal Jwt jwt,
            @RequestBody(required = false) Map<String, Object> body
    ) {
        return employeeSearchService.search(jwt, body);
    }

    /** AI 에이전트용 보유기술/스킬셋 보유자 목록 조회 (#143, JEV-206). */
    @Operation(
            summary = "보유기술·스킬셋 보유자 목록 조회",
            description = "[인증 전체] memberSkillId 또는 skillsetId(택1) 보유자 목록을 반환합니다. 조회 범위 안 직원은 employeeId·name·level·경력(·jobGradeId)을, 범위 밖 직원은 익명({years, level}, 1년 단위 반올림·셔플)으로 포함합니다."
    )
    @GetMapping("/employees/holders")
    public EmployeeHoldersResponse getEmployeeHolders(
            @AuthenticationPrincipal Jwt jwt,
            @RequestParam(required = false) String memberSkillId,
            @RequestParam(required = false) String skillsetId
    ) {
        return employeeQueryService.getHolders(jwt, memberSkillId, skillsetId);
    }

    /** API-035: 직원 통합 프로필 상세 모달 조회 (확정 경력 + 검토 중 항목). */
    @Operation(
            summary = "직원 통합 프로필 상세 조회 (API-035)",
            description = "[역할별 조회 범위] 특정 직원의 확정 경력·보유 기술·자격·수상 및 검토 중 항목을 통합 조회합니다."
    )
    @GetMapping("/employees/{employeeId}")
    public EmployeeDetailResponse getEmployeeDetail(
            @AuthenticationPrincipal Jwt jwt,
            @Parameter(description = "직원 ID (예: V069)") @PathVariable String employeeId
    ) {
        return employeeQueryService.getEmployeeDetail(jwt, employeeId);
    }

    /** API-036: PM 투입 가능 여부 조회 (participation 기간 비교 + 기술 합집합 필터). */
    @Operation(
            summary = "PM 투입 가능 인력 조회 (API-036)",
            description = "[역할별 조회 범위] 조회 기간(일/월 단위)의 프로젝트 투입 이력과 기술(합집합) 필터를 기준으로 투입 가능 여부를 조회합니다."
    )
    @GetMapping("/availability/employees")
    public EmployeeAvailabilityResponse getAvailability(
            @AuthenticationPrincipal Jwt jwt,
            @Parameter(description = "조회 시작일 (YYYY-MM-DD)") @RequestParam(required = false) String startDate,
            @Parameter(description = "조회 종료일 (YYYY-MM-DD)") @RequestParam(required = false) String endDate,
            @Parameter(description = "조회 시작월 (YYYY-MM)") @RequestParam(required = false) String startMonth,
            @Parameter(description = "조회 종료월 (YYYY-MM)") @RequestParam(required = false) String endMonth,
            @Parameter(description = "보유 기술 표준 ID 목록 (합집합 필터)") @RequestParam(required = false) List<String> skillIds,
            @Parameter(description = "소속 팀 ID 필터") @RequestParam(required = false) String teamId,
            @Parameter(description = "투입 가능 상태 필터") @RequestParam(required = false) String status,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size
    ) {
        return employeeQueryService.getAvailability(
                jwt, startDate, endDate, startMonth, endMonth, skillIds, teamId, status, page, size
        );
    }
}
