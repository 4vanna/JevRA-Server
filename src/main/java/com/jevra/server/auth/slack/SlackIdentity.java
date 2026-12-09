package com.jevra.server.auth.slack;

/** 검증된 Slack OIDC ID 토큰에서 추출한 사용자 신원. */
public record SlackIdentity(
        String teamId,
        String userId,
        String email,
        boolean emailVerified,
        String name
) {
}
