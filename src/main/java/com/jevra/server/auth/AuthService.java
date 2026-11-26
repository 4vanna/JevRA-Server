package com.jevra.server.auth;

import com.jevra.server.auth.RefreshTokenRepository.StoredRefreshToken;
import com.jevra.server.auth.dto.GoogleLoginRequest;
import com.jevra.server.auth.dto.LoginRequest;
import com.jevra.server.auth.dto.SignupRequest;
import com.jevra.server.auth.dto.TokenResponse;
import com.jevra.server.auth.google.GoogleTokenVerifier;
import com.jevra.server.auth.google.GoogleUser;
import com.jevra.server.user.Role;
import com.jevra.server.user.User;
import com.jevra.server.user.UserRepository;
import com.jevra.server.user.dto.UserResponse;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Instant;
import java.util.Base64;
import java.util.HexFormat;
import javax.sql.DataSource;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

@Service
public class AuthService {

    private static final String INVALID_LOGIN = "이메일 또는 비밀번호가 올바르지 않습니다.";
    private static final String INVALID_REFRESH = "다시 로그인해 주세요.";

    private final UserRepository userRepository;
    private final RefreshTokenRepository refreshTokenRepository;
    private final AccessTokenIssuer accessTokenIssuer;
    private final EmailVerificationService emailVerificationService;
    private final GoogleTokenVerifier googleTokenVerifier;
    private final PasswordEncoder passwordEncoder;
    private final AuthProperties properties;
    private final SecureRandom secureRandom = new SecureRandom();

    /**
     * PostgreSQL 작업을 묶는 트랜잭션.
     * Neo4j 의존성이 있으면 Spring 기본 트랜잭션 매니저가 Neo4j용이 되어 @Transactional이 Neo4j에 접속하려 한다.
     * 그래서 DataSource 전용 매니저로 직접 트랜잭션을 연다. (빈으로 등록하면 Neo4j 자동 설정이 꺼지므로 등록하지 않는다.)
     */
    private final TransactionTemplate tx;

    public AuthService(UserRepository userRepository,
                       RefreshTokenRepository refreshTokenRepository,
                       AccessTokenIssuer accessTokenIssuer,
                       EmailVerificationService emailVerificationService,
                       GoogleTokenVerifier googleTokenVerifier,
                       PasswordEncoder passwordEncoder,
                       AuthProperties properties,
                       DataSource dataSource) {
        this.userRepository = userRepository;
        this.refreshTokenRepository = refreshTokenRepository;
        this.accessTokenIssuer = accessTokenIssuer;
        this.emailVerificationService = emailVerificationService;
        this.googleTokenVerifier = googleTokenVerifier;
        this.passwordEncoder = passwordEncoder;
        this.properties = properties;
        this.tx = new TransactionTemplate(new DataSourceTransactionManager(dataSource));
    }

    /** 이메일 인증을 마친 사용자만 가입시킨다. 토큰은 발급하지 않고, 로그인할 때 발급한다. */
    public UserResponse signup(SignupRequest request) {
        return tx.execute(status -> doSignup(request));
    }

    private UserResponse doSignup(SignupRequest request) {
        String email = normalize(request.email());
        if (userRepository.findByEmail(email).isPresent()) {
            throw new AuthException(HttpStatus.CONFLICT, "이미 가입된 이메일입니다.");
        }
        emailVerificationService.checkAllowedDomain(email);
        emailVerificationService.requireVerified(email);
        try {
            User user = userRepository.insert(
                    email, passwordEncoder.encode(request.password()), request.name().trim(), request.role());
            emailVerificationService.consume(email);
            return UserResponse.from(user);
        } catch (DuplicateKeyException e) {
            // 같은 이메일로 동시에 가입 요청이 들어온 경우
            throw new AuthException(HttpStatus.CONFLICT, "이미 가입된 이메일입니다.");
        }
    }

    public TokenResponse login(LoginRequest request) {
        return tx.execute(status -> doLogin(request));
    }

    private TokenResponse doLogin(LoginRequest request) {
        User user = userRepository.findByEmail(normalize(request.email()))
                .orElseThrow(() -> new AuthException(HttpStatus.UNAUTHORIZED, INVALID_LOGIN));
        // Google로만 가입한 계정은 비밀번호가 없다.
        if (user.passwordHash() == null || !passwordEncoder.matches(request.password(), user.passwordHash())) {
            throw new AuthException(HttpStatus.UNAUTHORIZED, INVALID_LOGIN);
        }
        return issueTokens(user);
    }

    /**
     * Google ID 토큰으로 로그인한다. Google이 이메일을 인증했으므로 이메일 인증코드 단계는 거치지 않는다.
     * 1) 이미 연결된 Google 계정이면 그 사용자로 로그인
     * 2) 같은 이메일의 기존 계정이 있으면 Google 계정을 연결
     * 3) 둘 다 없으면 허용 도메인 검사 후 새 계정 생성 (역할을 비우면 PM)
     */
    public TokenResponse loginWithGoogle(GoogleLoginRequest request) {
        // Google 공개키 조회(네트워크)는 DB 트랜잭션 밖에서 한다.
        GoogleUser googleUser = googleTokenVerifier.verify(request.idToken());

        try {
            return tx.execute(status -> {
                User user = userRepository.findByGoogleId(googleUser.googleId())
                        .orElseGet(() -> linkOrCreate(googleUser, request.role()));
                return issueTokens(user);
            });
        } catch (DuplicateKeyException e) {
            // 같은 Google 계정으로 동시에 첫 로그인한 경우
            throw new AuthException(HttpStatus.CONFLICT, "이미 가입된 계정입니다. 다시 시도해 주세요.");
        }
    }

    private User linkOrCreate(GoogleUser googleUser, Role requestedRole) {
        String email = normalize(googleUser.email());
        return userRepository.findByEmail(email)
                .map(existing -> {
                    if (existing.googleId() != null) {
                        throw new AuthException(HttpStatus.CONFLICT, "다른 Google 계정과 연결된 이메일입니다.");
                    }
                    userRepository.linkGoogleId(existing.id(), googleUser.googleId());
                    return userRepository.findById(existing.id()).orElseThrow();
                })
                .orElseGet(() -> {
                    emailVerificationService.checkAllowedDomain(email);
                    Role role = requestedRole != null ? requestedRole : Role.PM;
                    return userRepository.insert(email, null, googleUser.name(), role, googleUser.googleId());
                });
    }

    /**
     * Refresh 토큰으로 새 Access·Refresh 토큰을 발급한다. 쓴 Refresh 토큰은 폐기한다(회전).
     * 이미 폐기된 토큰이 다시 들어오면 탈취로 보고 그 사용자의 Refresh 토큰을 모두 폐기한다.
     */
    public TokenResponse refresh(String refreshToken) {
        try {
            return tx.execute(status -> doRefresh(refreshToken));
        } catch (RefreshTokenReusedException e) {
            // 위 트랜잭션은 롤백되므로, 전체 폐기는 별도 트랜잭션으로 확정한다.
            tx.executeWithoutResult(status -> refreshTokenRepository.revokeAllForUser(e.userId));
            throw new AuthException(HttpStatus.UNAUTHORIZED, INVALID_REFRESH);
        }
    }

    private TokenResponse doRefresh(String refreshToken) {
        StoredRefreshToken stored = refreshTokenRepository.findByHash(hash(refreshToken))
                .orElseThrow(() -> new AuthException(HttpStatus.UNAUTHORIZED, INVALID_REFRESH));

        if (stored.revoked() || refreshTokenRepository.revokeIfActive(stored.id()) == 0) {
            throw new RefreshTokenReusedException(stored.userId());
        }
        if (stored.expiresAt().isBefore(Instant.now())) {
            throw new AuthException(HttpStatus.UNAUTHORIZED, INVALID_REFRESH);
        }

        User user = userRepository.findById(stored.userId())
                .orElseThrow(() -> new AuthException(HttpStatus.UNAUTHORIZED, INVALID_REFRESH));
        return issueTokens(user);
    }

    /** 이미 쓴 Refresh 토큰이 다시 들어온 경우. 트랜잭션 밖에서 사용자 토큰 전체 폐기를 하기 위한 내부 신호. */
    private static class RefreshTokenReusedException extends RuntimeException {
        private final long userId;

        RefreshTokenReusedException(long userId) {
            super(null, null, false, false);
            this.userId = userId;
        }
    }

    /** 로그아웃. 없는 토큰이어도 오류 없이 끝낸다. */
    public void logout(String refreshToken) {
        tx.executeWithoutResult(status -> refreshTokenRepository.findByHash(hash(refreshToken))
                .ifPresent(stored -> refreshTokenRepository.revokeIfActive(stored.id())));
    }


    private TokenResponse issueTokens(User user) {
        String accessToken = accessTokenIssuer.issue(user);

        byte[] random = new byte[32];
        secureRandom.nextBytes(random);
        String refreshToken = Base64.getUrlEncoder().withoutPadding().encodeToString(random);
        refreshTokenRepository.save(user.id(), hash(refreshToken), Instant.now().plus(properties.refreshTokenTtl()));

        return new TokenResponse(
                accessToken,
                "Bearer",
                properties.accessTokenTtl().toSeconds(),
                refreshToken,
                UserResponse.from(user));
    }

    private static String normalize(String email) {
        return EmailAddresses.normalize(email);
    }

    private static String hash(String token) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(token.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
