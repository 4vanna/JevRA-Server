package com.jevra.server.auth.dto;

import jakarta.validation.constraints.NotBlank;

/**
 * Slack OIDC 인가 코드 교환 로그인 요청 ({@code POST /api/v1/auth/slack}).
 *
 * <p>{@code nonce}는 필수다. 로그인을 시작한 앱만 알고 콜백 주소에는 실리지 않으므로,
 * {@code jevra://} 콜백을 가로챈 다른 앱이 인가 코드만으로 로그인하지 못하게 한다 (#183).
 */
public record SlackLoginRequest(
        @NotBlank String code,
        @NotBlank String redirectUri,
        @NotBlank String nonce
) {
}
