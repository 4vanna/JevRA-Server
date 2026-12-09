package com.jevra.server.auth.dto;

import jakarta.validation.constraints.NotBlank;

/**
 * Slack OIDC 인가 코드 교환 로그인 요청 ({@code POST /api/v1/auth/slack}).
 */
public record SlackLoginRequest(
        @NotBlank String code,
        @NotBlank String redirectUri,
        String nonce
) {
}
