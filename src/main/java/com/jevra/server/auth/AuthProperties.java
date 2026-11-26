package com.jevra.server.auth;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Locale;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * jevra.auth.* 설정.
 *
 * @param jwtSecret                  Access 토큰 서명 키(HS256). 32바이트 이상. 환경변수 JWT_SECRET.
 * @param issuer                     Access 토큰 발급자(iss).
 * @param accessTokenTtl             Access 토큰 유효 시간.
 * @param refreshTokenTtl            Refresh 토큰 유효 시간.
 * @param allowedEmailDomains        가입을 허용할 이메일 도메인. 환경변수 ALLOWED_EMAIL_DOMAINS(쉼표 구분). 비우면 모두 허용.
 * @param verificationCodeTtl        인증코드 유효 시간. 기본 5분.
 * @param verificationResendCooldown 인증코드 재발송 대기 시간. 기본 60초.
 * @param verificationMaxAttempts    인증코드 입력 허용 횟수. 기본 5회.
 * @param verifiedSignupWindow       인증 완료 후 회원가입을 마쳐야 하는 시간. 기본 30분.
 * @param googleClientIds            Google 로그인 ID 토큰의 aud로 허용할 OAuth 클라이언트 ID.
 *                                   환경변수 GOOGLE_CLIENT_IDS(쉼표 구분). 비우면 Google 로그인은 503.
 */
@ConfigurationProperties(prefix = "jevra.auth")
public record AuthProperties(
        String jwtSecret,
        String issuer,
        Duration accessTokenTtl,
        Duration refreshTokenTtl,
        List<String> allowedEmailDomains,
        Duration verificationCodeTtl,
        Duration verificationResendCooldown,
        Integer verificationMaxAttempts,
        Duration verifiedSignupWindow,
        List<String> googleClientIds
) {

    public AuthProperties {
        if (jwtSecret == null || jwtSecret.getBytes(StandardCharsets.UTF_8).length < 32) {
            throw new IllegalStateException("JWT_SECRET은 32바이트 이상이어야 합니다.");
        }
        allowedEmailDomains = allowedEmailDomains == null
                ? List.of()
                : allowedEmailDomains.stream()
                        .map(domain -> domain.trim().toLowerCase(Locale.ROOT))
                        .map(domain -> domain.startsWith("@") ? domain.substring(1) : domain)
                        .filter(domain -> !domain.isEmpty())
                        .toList();
        if (verificationCodeTtl == null) {
            verificationCodeTtl = Duration.ofMinutes(5);
        }
        if (verificationResendCooldown == null) {
            verificationResendCooldown = Duration.ofSeconds(60);
        }
        if (verificationMaxAttempts == null) {
            verificationMaxAttempts = 5;
        }
        if (verifiedSignupWindow == null) {
            verifiedSignupWindow = Duration.ofMinutes(30);
        }
        googleClientIds = googleClientIds == null
                ? List.of()
                : googleClientIds.stream()
                        .map(String::trim)
                        .filter(id -> !id.isEmpty())
                        .toList();
    }
}
