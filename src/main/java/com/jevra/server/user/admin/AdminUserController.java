package com.jevra.server.user.admin;

import com.jevra.server.user.Role;
import com.jevra.server.user.admin.dto.AdminUserItem;
import com.jevra.server.user.admin.dto.AdminUserListResponse;
import com.jevra.server.user.admin.dto.CreateUserRequest;
import com.jevra.server.user.admin.dto.UpdateUserRequest;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/** HR 사용자 관리 API (사전 등록 + API-061~063). 모두 HR 전용이다. */
@Tag(name = "14. HR 사용자 관리", description = "HR 전용 사용자 사전 등록, 활성 사용자 목록 조회, 역할·팀·직무·직책 수정 및 계정 소프트 삭제")
@RestController
@RequestMapping("/api/v1/admin/users")
@PreAuthorize("hasRole('HR')")
public class AdminUserController {

    private final AdminUserService service;

    public AdminUserController(AdminUserService service) {
        this.service = service;
    }

    /** HR 사용자 사전 등록 (Slack OIDC 로그인 전용, 비밀번호 없음). */
    @Operation(
            summary = "사용자 사전 등록 (Slack 로그인 전용)",
            description = "[HR 전용] 비밀번호 없는 활성 계정을 사전 등록합니다(이메일 도메인 제한 없음). employeeId를 생략하면 V201~ 미사용 사번을 자동 발급합니다."
    )
    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public AdminUserItem create(
            @Valid @RequestBody CreateUserRequest request,
            @AuthenticationPrincipal Jwt jwt
    ) {
        return service.create(currentUserId(jwt), request);
    }

    /** API-061: 활성 사용자 목록. {@code q}는 이름·이메일·구성원 ID 부분 일치. */
    @Operation(
            summary = "활성 사용자 목록 조회 (API-061)",
            description = "[HR 전용] 활성 계정 목록을 이름·이메일·구성원 ID 검색어, 역할, 팀 조건으로 페이지네이션 조회합니다."
    )
    @GetMapping
    public AdminUserListResponse list(
            @Parameter(description = "이름·이메일·구성원 ID 부분 일치 검색어") @RequestParam(required = false) String q,
            @Parameter(description = "역할 필터 (HR, PM, TEAM_LEAD, EMPLOYEE)") @RequestParam(required = false) Role role,
            @Parameter(description = "소속 팀 ID 필터") @RequestParam(required = false) String teamId,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size,
            @AuthenticationPrincipal Jwt jwt
    ) {
        return service.list(currentUserId(jwt), q, role, teamId, page, size);
    }

    /** API-062: 역할·팀·대표 직무·직책 부분 수정. */
    @Operation(
            summary = "사용자 역할·소속 정보 수정 (API-062)",
            description = "[HR 전용] 대상 사용자의 역할, 소속 팀, 대표 직무, 직책을 부분 수정합니다."
    )
    @PatchMapping("/{userId}")
    public AdminUserItem update(
            @Parameter(description = "대상 사용자 ID") @PathVariable long userId,
            @Valid @RequestBody UpdateUserRequest request,
            @AuthenticationPrincipal Jwt jwt
    ) {
        return service.update(currentUserId(jwt), userId, request);
    }

    /** API-063: 소프트 삭제. 그 계정의 Refresh 토큰을 모두 폐기한다. 이미 삭제된 계정이면 그대로 204. */
    @Operation(
            summary = "사용자 계정 소프트 삭제 (API-063)",
            description = "[HR 전용] 대상 계정을 비활성(소프트 삭제) 처리하고 발급된 Refresh 토큰을 모두 폐기합니다. 이미 삭제된 계정이면 204를 반환합니다."
    )
    @DeleteMapping("/{userId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void delete(
            @Parameter(description = "삭제할 사용자 ID") @PathVariable long userId,
            @AuthenticationPrincipal Jwt jwt
    ) {
        service.delete(currentUserId(jwt), userId);
    }

    private static long currentUserId(Jwt jwt) {
        return Long.parseLong(jwt.getSubject());
    }
}
