package com.jevra.server.auth;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * jevra.auth.* 설정.
 *
 * @param jwtSecret       Access 토큰 서명 키(HS256). 32바이트 이상. 환경변수 JWT_SECRET.
 * @param issuer          Access 토큰 발급자(iss).
 * @param accessTokenTtl  Access 토큰 유효 시간.
 * @param refreshTokenTtl Refresh 토큰 유효 시간.
 * @param googleClientIds Google ID 토큰의 aud로 허용할 OAuth 클라이언트 ID 목록. 환경변수 GOOGLE_CLIENT_IDS(쉼표 구분).
 */
@ConfigurationProperties(prefix = "jevra.auth")
public record AuthProperties(
        String jwtSecret,
        String issuer,
        Duration accessTokenTtl,
        Duration refreshTokenTtl,
        List<String> googleClientIds
) {

    public AuthProperties {
        if (jwtSecret == null || jwtSecret.getBytes(StandardCharsets.UTF_8).length < 32) {
            throw new IllegalStateException("JWT_SECRET은 32바이트 이상이어야 합니다.");
        }
        googleClientIds = googleClientIds == null
                ? List.of()
                : googleClientIds.stream().map(String::trim).filter(id -> !id.isEmpty()).toList();
    }
}
