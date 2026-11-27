package com.jevra.server.auth;

import com.jevra.server.user.User;
import java.time.Instant;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.JwsHeader;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.security.oauth2.jwt.JwtEncoderParameters;
import org.springframework.stereotype.Component;

/** 우리 서비스의 Access 토큰(JWT, HS256)을 만든다. 검증은 SecurityConfig의 JwtDecoder가 한다. */
@Component
public class AccessTokenIssuer {

    private final JwtEncoder jwtEncoder;
    private final AuthProperties properties;

    public AccessTokenIssuer(JwtEncoder jwtEncoder, AuthProperties properties) {
        this.jwtEncoder = jwtEncoder;
        this.properties = properties;
    }

    public String issue(User user) {
        Instant now = Instant.now();
        JwtClaimsSet.Builder claimsBuilder = JwtClaimsSet.builder()
                .issuer(properties.issuer())
                .subject(String.valueOf(user.id()))
                .issuedAt(now)
                .expiresAt(now.plus(properties.accessTokenTtl()))
                .claim("email", user.email())
                .claim("role", user.role().name());
        if (user.employeeId() != null && !user.employeeId().isBlank()) {
            claimsBuilder.claim("employeeId", user.employeeId());
        }
        JwsHeader header = JwsHeader.with(MacAlgorithm.HS256).build();
        return jwtEncoder.encode(JwtEncoderParameters.from(header, claimsBuilder.build())).getTokenValue();
    }
}
