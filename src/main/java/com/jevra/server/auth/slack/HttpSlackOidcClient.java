package com.jevra.server.auth.slack;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.jevra.server.auth.AuthException;
import java.net.http.HttpClient;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.security.oauth2.core.DelegatingOAuth2TokenValidator;
import org.springframework.security.oauth2.core.OAuth2Error;
import org.springframework.security.oauth2.core.OAuth2TokenValidator;
import org.springframework.security.oauth2.core.OAuth2TokenValidatorResult;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtException;
import org.springframework.security.oauth2.jwt.JwtValidators;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.stereotype.Component;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

/**
 * Slack OIDC 토큰 교환({@code openid.connect.token}) 및 JWKS 기반 ID 토큰 검증 클라이언트.
 *
 * <p>내부 {@link NimbusJwtDecoder}는 우리 Access 토큰용 {@link JwtDecoder} 빈과 충돌하지 않도록
 * Spring 빈으로 등록하지 않고 지연 초기화한다.
 */
@Component
public class HttpSlackOidcClient implements SlackOidcClient {

    private static final Logger log = LoggerFactory.getLogger(HttpSlackOidcClient.class);
    private static final String SLACK_ISSUER = "https://slack.com";
    private static final String TOKEN_URL = "https://slack.com/api/openid.connect.token";
    private static final String JWK_SET_URI = "https://slack.com/openid/connect/keys";
    private static final String CLAIM_TEAM_ID = "https://slack.com/team_id";
    private static final String CLAIM_USER_ID = "https://slack.com/user_id";

    private final SlackOidcProperties properties;
    private final RestClient restClient;
    private volatile JwtDecoder idTokenDecoder;

    @Autowired
    public HttpSlackOidcClient(SlackOidcProperties properties) {
        this.properties = properties;
        HttpClient http = HttpClient.newBuilder()
                .connectTimeout(properties.connectTimeout())
                .build();
        var factory = new JdkClientHttpRequestFactory(http);
        factory.setReadTimeout(properties.readTimeout());
        this.restClient = RestClient.builder().requestFactory(factory).build();
    }

    /** 테스트 전용 생성자 (외부 JWKS/토큰 엔드포인트 없이 검증 로직 테스트). */
    HttpSlackOidcClient(SlackOidcProperties properties, RestClient restClient, JwtDecoder idTokenDecoder) {
        this.properties = properties;
        this.restClient = restClient;
        this.idTokenDecoder = idTokenDecoder;
    }

    @Override
    public SlackIdentity exchangeAndVerify(String code, String redirectUri, String expectedNonce) {
        MultiValueMap<String, String> form = new LinkedMultiValueMap<>();
        form.add("client_id", properties.clientId());
        form.add("client_secret", properties.clientSecret());
        form.add("code", code);
        form.add("redirect_uri", redirectUri);

        TokenExchangeResponse response;
        try {
            response = restClient.post()
                    .uri(TOKEN_URL)
                    .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                    .body(form)
                    .retrieve()
                    .body(TokenExchangeResponse.class);
        } catch (RestClientException e) {
            log.warn("Slack OIDC 토큰 교환 요청 실패: {}", e.getMessage());
            throw new AuthException(HttpStatus.SERVICE_UNAVAILABLE, "Slack 인증 서버에 연결할 수 없습니다.");
        }

        if (response == null || !response.ok() || isBlank(response.idToken())) {
            String error = response == null ? "empty_response" : response.error();
            log.warn("Slack OIDC 토큰 교환 거부 (error={})", error);
            throw new AuthException(HttpStatus.UNAUTHORIZED, "Slack 인증 코드가 유효하지 않습니다.");
        }

        return verifyIdToken(response.idToken(), expectedNonce);
    }

    SlackIdentity verifyIdToken(String idToken, String expectedNonce) {
        Jwt jwt;
        try {
            jwt = decoder().decode(idToken);
        } catch (JwtException e) {
            log.debug("Slack ID 토큰 검증 실패: {}", e.getMessage());
            throw new AuthException(HttpStatus.UNAUTHORIZED, "Slack ID 토큰이 유효하지 않습니다.");
        }

        // nonce가 없으면 확인을 건너뛰지 않고 실패시킨다 (#183).
        if (isBlank(expectedNonce) || !expectedNonce.trim().equals(jwt.getClaimAsString("nonce"))) {
            throw new AuthException(HttpStatus.UNAUTHORIZED, "Slack 인증 nonce가 일치하지 않습니다.");
        }

        String teamId = trimToNull(jwt.getClaimAsString(CLAIM_TEAM_ID));
        String userId = trimToNull(jwt.getClaimAsString(CLAIM_USER_ID));
        if (userId == null) {
            userId = trimToNull(jwt.getSubject());
        }
        String email = trimToNull(jwt.getClaimAsString("email"));
        if (teamId == null || userId == null || email == null) {
            throw new AuthException(HttpStatus.UNAUTHORIZED, "Slack ID 토큰에 필수 사용자 정보가 없습니다.");
        }

        boolean emailVerified = Boolean.TRUE.equals(jwt.getClaimAsBoolean("email_verified"));
        String name = trimToNull(jwt.getClaimAsString("name"));
        return new SlackIdentity(teamId, userId, email, emailVerified, name != null ? name : email);
    }

    private JwtDecoder decoder() {
        JwtDecoder current = this.idTokenDecoder;
        if (current != null) {
            return current;
        }
        synchronized (this) {
            if (this.idTokenDecoder == null) {
                NimbusJwtDecoder nimbus = NimbusJwtDecoder.withJwkSetUri(JWK_SET_URI).build();
                nimbus.setJwtValidator(tokenValidator(properties.clientId()));
                this.idTokenDecoder = nimbus;
            }
            return this.idTokenDecoder;
        }
    }

    static OAuth2TokenValidator<Jwt> tokenValidator(String clientId) {
        OAuth2TokenValidator<Jwt> audienceValidator = jwt ->
                jwt.getAudience() != null && jwt.getAudience().contains(clientId)
                        ? OAuth2TokenValidatorResult.success()
                        : OAuth2TokenValidatorResult.failure(
                                new OAuth2Error("invalid_token", "허용되지 않은 Slack 클라이언트 토큰입니다.", null));
        return new DelegatingOAuth2TokenValidator<>(
                JwtValidators.createDefaultWithIssuer(SLACK_ISSUER),
                audienceValidator
        );
    }

    private static boolean isBlank(String value) {
        return value == null || value.isBlank();
    }

    private static String trimToNull(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    private record TokenExchangeResponse(
            boolean ok,
            String error,
            @JsonProperty("id_token") String idToken
    ) {
    }
}
