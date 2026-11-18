package com.jevra.server.auth.google;

import com.jevra.server.auth.AuthException;
import com.jevra.server.auth.AuthProperties;
import java.util.List;
import java.util.Set;
import java.util.function.Predicate;
import org.springframework.http.HttpStatus;
import org.springframework.security.oauth2.core.DelegatingOAuth2TokenValidator;
import org.springframework.security.oauth2.core.OAuth2Error;
import org.springframework.security.oauth2.core.OAuth2TokenValidator;
import org.springframework.security.oauth2.core.OAuth2TokenValidatorResult;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtException;
import org.springframework.security.oauth2.jwt.JwtValidators;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.stereotype.Component;

/**
 * Google 공개키(JWKS)로 ID 토큰 서명을 확인하고 iss, aud, 만료, 이메일 인증 여부를 검사한다.
 * 이 decoder는 일부러 Spring 빈으로 등록하지 않는다. 빈으로 두면 우리 Access 토큰용 JwtDecoder와 충돌한다.
 */
@Component
public class NimbusGoogleTokenVerifier implements GoogleTokenVerifier {

    private static final String JWK_SET_URI = "https://www.googleapis.com/oauth2/v3/certs";
    private static final Set<String> GOOGLE_ISSUERS =
            Set.of("https://accounts.google.com", "accounts.google.com");

    private final List<String> clientIds;
    private final NimbusJwtDecoder decoder;

    public NimbusGoogleTokenVerifier(AuthProperties properties) {
        this.clientIds = properties.googleClientIds();
        this.decoder = NimbusJwtDecoder.withJwkSetUri(JWK_SET_URI).build();
        this.decoder.setJwtValidator(new DelegatingOAuth2TokenValidator<>(
                JwtValidators.createDefault(),
                // iss가 "accounts.google.com"처럼 URL이 아닐 수 있어 문자열로 읽는다.
                claim(jwt -> GOOGLE_ISSUERS.contains(jwt.getClaimAsString("iss")),
                        "Google 토큰 발급자가 아닙니다."),
                claim(jwt -> jwt.getAudience() != null && jwt.getAudience().stream().anyMatch(clientIds::contains),
                        "허용되지 않은 클라이언트의 토큰입니다.")));
    }

    @Override
    public GoogleUser verify(String idToken) {
        if (clientIds.isEmpty()) {
            throw new AuthException(HttpStatus.SERVICE_UNAVAILABLE, "Google 로그인이 설정되지 않았습니다.");
        }

        Jwt jwt;
        try {
            jwt = decoder.decode(idToken);
        } catch (JwtException e) {
            throw new AuthException(HttpStatus.UNAUTHORIZED, "Google 토큰이 유효하지 않습니다.");
        }

        String email = jwt.getClaimAsString("email");
        if (email == null || !Boolean.TRUE.equals(jwt.getClaimAsBoolean("email_verified"))) {
            throw new AuthException(HttpStatus.UNAUTHORIZED, "이메일 인증이 완료된 Google 계정이 아닙니다.");
        }

        String name = jwt.getClaimAsString("name");
        return new GoogleUser(jwt.getSubject(), email, name != null ? name : email);
    }

    private static OAuth2TokenValidator<Jwt> claim(Predicate<Jwt> test, String message) {
        return jwt -> test.test(jwt)
                ? OAuth2TokenValidatorResult.success()
                : OAuth2TokenValidatorResult.failure(new OAuth2Error("invalid_token", message, null));
    }
}
