package com.jevra.server.user.admin.dto;

import com.jevra.server.user.Role;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

/**
 * HR의 사용자 사전 등록 요청 ({@code POST /api/v1/admin/users}).
 * 비밀번호 없이({@code password_hash = NULL}) Slack 로그인 전용 계정을 생성하며, 이메일 도메인 제한을 두지 않는다.
 * {@code employeeId}를 비우면 {@code V201}~ 미사용 사번을 자동 발급하고 {@code employee} 기본 행을 연결한다.
 */
public record CreateUserRequest(
        @NotBlank @Email @Size(max = 255) String email,
        @NotBlank @Size(max = 100) String name,
        @NotNull Role role,
        @Size(max = 20) String employeeId,
        String teamId,
        String jobId,
        @Size(max = 50) String position
) {
}
