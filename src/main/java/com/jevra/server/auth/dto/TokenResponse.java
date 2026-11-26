package com.jevra.server.auth.dto;

import com.jevra.server.user.dto.UserResponse;

/**
 * 로그인·회원가입·토큰 재발급 응답.
 *
 * @param expiresIn Access 토큰 남은 시간(초)
 */
public record TokenResponse(
        String accessToken,
        String tokenType,
        long expiresIn,
        String refreshToken,
        UserResponse user
) {
}
