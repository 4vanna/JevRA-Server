package com.jevra.server.user.admin;

import com.jevra.server.user.Role;
import com.jevra.server.user.admin.dto.AdminUserItem;
import com.jevra.server.user.admin.dto.AdminUserListResponse;
import com.jevra.server.user.admin.dto.UpdateUserRequest;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/** HR 사용자 관리 API (API-061~063). 모두 HR 전용이다. */
@RestController
@RequestMapping("/api/v1/admin/users")
@PreAuthorize("hasRole('HR')")
public class AdminUserController {

    private final AdminUserService service;

    public AdminUserController(AdminUserService service) {
        this.service = service;
    }

    /** API-061: 활성 사용자 목록. {@code q}는 이름·이메일·구성원 ID 부분 일치. */
    @GetMapping
    public AdminUserListResponse list(
            @RequestParam(required = false) String q,
            @RequestParam(required = false) Role role,
            @RequestParam(required = false) String teamId,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size,
            @AuthenticationPrincipal Jwt jwt
    ) {
        return service.list(currentUserId(jwt), q, role, teamId, page, size);
    }

    /** API-062: 역할·팀·대표 직무·직책 부분 수정. */
    @PatchMapping("/{userId}")
    public AdminUserItem update(
            @PathVariable long userId,
            @Valid @RequestBody UpdateUserRequest request,
            @AuthenticationPrincipal Jwt jwt
    ) {
        return service.update(currentUserId(jwt), userId, request);
    }

    /** API-063: 소프트 삭제. 그 계정의 Refresh 토큰을 모두 폐기한다. 이미 삭제된 계정이면 그대로 204. */
    @DeleteMapping("/{userId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void delete(@PathVariable long userId, @AuthenticationPrincipal Jwt jwt) {
        service.delete(currentUserId(jwt), userId);
    }

    private static long currentUserId(Jwt jwt) {
        return Long.parseLong(jwt.getSubject());
    }
}
