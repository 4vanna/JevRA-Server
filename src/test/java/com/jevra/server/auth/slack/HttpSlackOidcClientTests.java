package com.jevra.server.auth.slack;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.jevra.server.auth.AuthException;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.RSASSASigner;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jose.jwk.gen.RSAKeyGenerator;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import java.time.Instant;
import java.util.Date;
import java.util.List;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.web.client.RestClient;

class HttpSlackOidcClientTests {

    private static final String CLIENT_ID = "12345.67890";
    private static RSAKey rsaKey;
    private static HttpSlackOidcClient client;

    @BeforeAll
    static void setUp() throws Exception {
        rsaKey = new RSAKeyGenerator(2048).keyID("slack-test-key").generate();
        NimbusJwtDecoder decoder = NimbusJwtDecoder.withPublicKey(rsaKey.toRSAPublicKey()).build();
        decoder.setJwtValidator(HttpSlackOidcClient.tokenValidator(CLIENT_ID));

        SlackOidcProperties props = new SlackOidcProperties(
                true, CLIENT_ID, "secret", "T01ALLOWED",
                List.of("http://localhost:5173/auth/slack/callback"), null, null);
        client = new HttpSlackOidcClient(props, RestClient.create(), decoder);
    }

    @Test
    void 유효한_ID_토큰이면_신원_정보를_추출한다() throws Exception {
        String token = sign(baseClaims()
                .claim("nonce", "n-123")
                .claim("https://slack.com/user_id", "U999")
                .build());

        SlackIdentity identity = client.verifyIdToken(token, "n-123");
        assertThat(identity.teamId()).isEqualTo("T01ALLOWED");
        assertThat(identity.userId()).isEqualTo("U999");
        assertThat(identity.email()).isEqualTo("alice@partner.io");
        assertThat(identity.emailVerified()).isTrue();
        assertThat(identity.name()).isEqualTo("Alice");
    }

    @Test
    void nonce가_다르면_401을_반환한다() throws Exception {
        String token = sign(baseClaims().claim("nonce", "actual").build());

        assertThatThrownBy(() -> client.verifyIdToken(token, "expected"))
                .isInstanceOf(AuthException.class)
                .extracting(ex -> ((AuthException) ex).getStatus())
                .isEqualTo(HttpStatus.UNAUTHORIZED);
    }

    @Test
    void nonce가_없으면_ID_토큰에_nonce가_있어도_401을_반환한다() throws Exception {
        String token = sign(baseClaims().claim("nonce", "n-123").build());

        for (String missing : new String[] {null, "", "  "}) {
            assertThatThrownBy(() -> client.verifyIdToken(token, missing))
                    .isInstanceOf(AuthException.class)
                    .extracting(ex -> ((AuthException) ex).getStatus())
                    .isEqualTo(HttpStatus.UNAUTHORIZED);
        }
    }

    @Test
    void aud_또는_iss가_다르면_401을_반환한다() throws Exception {
        String wrongAud = sign(baseClaims().audience("other-client").build());
        String wrongIss = sign(baseClaims().issuer("https://evil.example").build());

        assertThatThrownBy(() -> client.verifyIdToken(wrongAud, null))
                .isInstanceOf(AuthException.class)
                .extracting(ex -> ((AuthException) ex).getStatus())
                .isEqualTo(HttpStatus.UNAUTHORIZED);
        assertThatThrownBy(() -> client.verifyIdToken(wrongIss, null))
                .isInstanceOf(AuthException.class)
                .extracting(ex -> ((AuthException) ex).getStatus())
                .isEqualTo(HttpStatus.UNAUTHORIZED);
    }

    @Test
    void team_id가_없으면_401을_반환한다() throws Exception {
        String missingTeam = sign(new JWTClaimsSet.Builder()
                .issuer("https://slack.com")
                .audience(CLIENT_ID)
                .subject("U001")
                .issueTime(Date.from(Instant.now()))
                .expirationTime(Date.from(Instant.now().plusSeconds(300)))
                .claim("email", "alice@partner.io")
                .claim("email_verified", true)
                .claim("nonce", "n-123")
                .build());

        assertThatThrownBy(() -> client.verifyIdToken(missingTeam, "n-123"))
                .isInstanceOf(AuthException.class)
                .hasMessageContaining("필수 사용자 정보")
                .extracting(ex -> ((AuthException) ex).getStatus())
                .isEqualTo(HttpStatus.UNAUTHORIZED);
    }

    private static JWTClaimsSet.Builder baseClaims() {
        Instant now = Instant.now();
        return new JWTClaimsSet.Builder()
                .issuer("https://slack.com")
                .audience(CLIENT_ID)
                .subject("U001")
                .issueTime(Date.from(now))
                .expirationTime(Date.from(now.plusSeconds(300)))
                .claim("https://slack.com/team_id", "T01ALLOWED")
                .claim("email", "alice@partner.io")
                .claim("email_verified", true)
                .claim("name", "Alice");
    }

    private static String sign(JWTClaimsSet claims) throws Exception {
        SignedJWT jwt = new SignedJWT(
                new JWSHeader.Builder(JWSAlgorithm.RS256).keyID(rsaKey.getKeyID()).build(),
                claims);
        jwt.sign(new RSASSASigner(rsaKey));
        return jwt.serialize();
    }
}
