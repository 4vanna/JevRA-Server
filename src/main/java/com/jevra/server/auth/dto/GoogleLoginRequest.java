package com.jevra.server.auth.dto;

import com.jevra.server.user.Role;
import jakarta.validation.constraints.NotBlank;

/**
 * @param idToken Electron 앱이 Google OAuth로 받은 ID 토큰
 * @param role    처음 로그인해 계정이 새로 만들어질 때만 사용. 비우면 PM.
 */
public record GoogleLoginRequest(@NotBlank String idToken, Role role) {
}
