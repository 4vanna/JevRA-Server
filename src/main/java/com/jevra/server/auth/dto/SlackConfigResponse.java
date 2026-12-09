package com.jevra.server.auth.dto;

/**
 * 프론트엔드 Slack 로그인 버튼 구성 정보 ({@code GET /api/v1/auth/slack/config}).
 */
public record SlackConfigResponse(
        boolean enabled,
        String clientId,
        String teamId
) {
    public static SlackConfigResponse disabled() {
        return new SlackConfigResponse(false, null, null);
    }
}
