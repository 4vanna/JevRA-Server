package com.jevra.server.auth;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Locale;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * jevra.auth.* 설정.
 *
 * @param jwtSecret           Access 토큰 서명 키(HS256). 32바이트 이상. 환경변수 JWT_SECRET.
 * @param issuer              Access 토큰 발급자(iss).
 * @param accessTokenTtl      Access 토큰 유효 시간.
 * @param refreshTokenTtl     Refresh 토큰 유효 시간.
 * @param allowedEmailDomains 가입을 허용할 이메일 도메인. 환경변수 ALLOWED_EMAIL_DOMAINS(쉼표 구분).
 *                            비우면 기본값 sk.com만 허용한다(모든 도메인을 여는 설정은 없다).
 */
@ConfigurationProperties(prefix = "jevra.auth")
public record AuthProperties(
        String jwtSecret,
        String issuer,
        Duration accessTokenTtl,
        Duration refreshTokenTtl,
        List<String> allowedEmailDomains
) {

    public static final String DEFAULT_EMAIL_DOMAIN = "sk.com";

    public AuthProperties {
        if (jwtSecret == null || jwtSecret.getBytes(StandardCharsets.UTF_8).length < 32) {
            throw new IllegalStateException("JWT_SECRET은 32바이트 이상이어야 합니다.");
        }
        List<String> domains = allowedEmailDomains == null
                ? List.of()
                : allowedEmailDomains.stream()
                        .map(domain -> domain.trim().toLowerCase(Locale.ROOT))
                        .map(domain -> domain.startsWith("@") ? domain.substring(1) : domain)
                        .filter(domain -> !domain.isEmpty())
                        .toList();
        allowedEmailDomains = domains.isEmpty() ? List.of(DEFAULT_EMAIL_DOMAIN) : domains;
    }
}
