package com.jevra.server.auth;

import com.jevra.server.auth.RefreshTokenRepository.StoredRefreshToken;
import com.jevra.server.auth.dto.LoginRequest;
import com.jevra.server.auth.dto.SignupRequest;
import com.jevra.server.auth.dto.SlackConfigResponse;
import com.jevra.server.auth.dto.SlackLoginRequest;
import com.jevra.server.auth.dto.TokenResponse;
import com.jevra.server.auth.slack.SlackIdentity;
import com.jevra.server.auth.slack.SlackOidcClient;
import com.jevra.server.auth.slack.SlackOidcProperties;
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
import java.util.Optional;
import javax.sql.DataSource;
import org.springframework.beans.factory.annotation.Autowired;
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
    private static final String SLACK_CONFLICT = "다른 Slack 계정이 이미 연결되어 있습니다.";

    private final UserRepository userRepository;
    private final RefreshTokenRepository refreshTokenRepository;
    private final AccessTokenIssuer accessTokenIssuer;
    private final PasswordEncoder passwordEncoder;
    private final AuthProperties properties;
    private final SlackOidcProperties slackProperties;
    private final SlackOidcClient slackOidcClient;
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
                       PasswordEncoder passwordEncoder,
                       AuthProperties properties,
                       DataSource dataSource) {
        this(userRepository, refreshTokenRepository, accessTokenIssuer, passwordEncoder, properties, null, null, dataSource);
    }

    @Autowired
    public AuthService(UserRepository userRepository,
                       RefreshTokenRepository refreshTokenRepository,
                       AccessTokenIssuer accessTokenIssuer,
                       PasswordEncoder passwordEncoder,
                       AuthProperties properties,
                       SlackOidcProperties slackProperties,
                       SlackOidcClient slackOidcClient,
                       DataSource dataSource) {
        this.userRepository = userRepository;
        this.refreshTokenRepository = refreshTokenRepository;
        this.accessTokenIssuer = accessTokenIssuer;
        this.passwordEncoder = passwordEncoder;
        this.properties = properties;
        this.slackProperties = slackProperties;
        this.slackOidcClient = slackOidcClient;
        this.tx = new TransactionTemplate(new DataSourceTransactionManager(dataSource));
    }

    /** 허용 도메인 이메일이면 바로 가입시킨다. 토큰은 발급하지 않고, 로그인할 때 발급한다. */
    public UserResponse signup(SignupRequest request) {
        String email = normalize(request.email());
        String employeeId = normalizeEmployeeId(request.employeeId());
        checkAllowedDomain(email);
        try {
            return tx.execute(status -> doSignup(request, email, employeeId));
        } catch (DuplicateKeyException e) {
            // 같은 이메일 또는 구성원 ID로 동시에 가입 요청이 들어온 경우:
            // 트랜잭션이 롤백된 뒤 충돌 원인을 판별한다 (PostgreSQL aborted transaction 방지).
            if (isEmployeeIdConflict(e, employeeId)) {
                throw new AuthException(HttpStatus.CONFLICT, "이미 연결된 구성원 ID입니다.");
            }
            throw new AuthException(HttpStatus.CONFLICT, "이미 가입된 이메일입니다.");
        }
    }

    private UserResponse doSignup(SignupRequest request, String email, String employeeId) {
        if (userRepository.findByEmail(email).isPresent()) {
            throw new AuthException(HttpStatus.CONFLICT, "이미 가입된 이메일입니다.");
        }
        String displayName = request.name().trim();
        // BCrypt 해시 계산 중 advisory lock을 점유하지 않도록 락 획득 전에 인코딩한다.
        String passwordHash = passwordEncoder.encode(request.password());

        String assignedEmployeeId = employeeId;
        if (assignedEmployeeId == null) {
            userRepository.lockEmployeeIdAllocation();
            assignedEmployeeId = userRepository.allocateAndCreateEmployee(displayName);
        } else {
            if (UserRepository.isSequentialEmployeeId(assignedEmployeeId)) {
                userRepository.lockEmployeeIdAllocation();
            }
            if (userRepository.findByEmployeeId(assignedEmployeeId).isPresent()) {
                throw new AuthException(HttpStatus.CONFLICT, "이미 연결된 구성원 ID입니다.");
            }
        }
        User user = userRepository.insert(
                email,
                passwordHash,
                displayName,
                request.role(),
                assignedEmployeeId);
        return UserResponse.from(user);
    }

    private boolean isEmployeeIdConflict(DuplicateKeyException e, String employeeId) {
        if (employeeId == null) {
            return false;
        }
        String message = e.getMessage();
        if (message != null && message.contains("uq_users_employee_id")) {
            return true;
        }
        return userRepository.findByEmployeeId(employeeId).isPresent();
    }

    public TokenResponse login(LoginRequest request) {
        return tx.execute(status -> doLogin(request));
    }

    private TokenResponse doLogin(LoginRequest request) {
        User user = userRepository.findByEmail(normalize(request.email()))
                .orElseThrow(() -> new AuthException(HttpStatus.UNAUTHORIZED, INVALID_LOGIN));
        // 예전 Google 가입 계정처럼 비밀번호가 없는 계정은 비밀번호 로그인을 할 수 없다.
        if (user.passwordHash() == null || !passwordEncoder.matches(request.password(), user.passwordHash())) {
            throw new AuthException(HttpStatus.UNAUTHORIZED, INVALID_LOGIN);
        }
        // HR이 삭제한 계정은 로그인할 수 없다. 계정 존재 여부를 드러내지 않도록 같은 메시지를 쓴다.
        if (!userRepository.isActive(user.id())) {
            throw new AuthException(HttpStatus.UNAUTHORIZED, INVALID_LOGIN);
        }
        return issueTokens(user);
    }

    public SlackConfigResponse slackConfig() {
        if (slackProperties == null || !slackProperties.isConfigured()) {
            return SlackConfigResponse.disabled();
        }
        String teamId = slackProperties.allowedTeamId().isEmpty() ? null : slackProperties.allowedTeamId();
        return new SlackConfigResponse(true, slackProperties.clientId(), teamId);
    }

    /**
     * Slack OIDC 인가 코드를 검증하고, HR이 사전에 등록한 활성 계정에 최초 1회 연동한 뒤 기존 JWT/Refresh 토큰을 발급한다.
     * 외부 HTTP 호출은 DB 트랜잭션 밖에서 수행한다.
     */
    public TokenResponse loginWithSlack(SlackLoginRequest request) {
        if (slackProperties == null || slackOidcClient == null || !slackProperties.isConfigured()) {
            throw new AuthException(HttpStatus.SERVICE_UNAVAILABLE, "Slack 로그인이 설정되지 않았습니다.");
        }
        String redirectUri = request.redirectUri().trim();
        if (!slackProperties.isAllowedRedirectUri(redirectUri)) {
            throw new AuthException(HttpStatus.BAD_REQUEST, "허용되지 않은 Slack redirectUri입니다.");
        }

        SlackIdentity identity = slackOidcClient.exchangeAndVerify(request.code().trim(), redirectUri, request.nonce());
        if (!identity.emailVerified()) {
            throw new AuthException(HttpStatus.UNAUTHORIZED, "이메일 인증이 완료된 Slack 계정이 아닙니다.");
        }
        if (!slackProperties.isAllowedTeam(identity.teamId())) {
            throw new AuthException(HttpStatus.FORBIDDEN, "허용되지 않은 Slack 워크스페이스입니다.");
        }

        String normalizedEmail = normalize(identity.email());
        try {
            return tx.execute(status -> doLoginWithSlack(identity.teamId(), identity.userId(), normalizedEmail));
        } catch (DuplicateKeyException e) {
            // 동일 Slack 계정의 동시 최초 로그인 경합: 롤백 후 연결 결과를 재확인한다.
            return tx.execute(status -> resolveAfterSlackLinkConflict(identity.teamId(), identity.userId(), normalizedEmail));
        }
    }

    private TokenResponse doLoginWithSlack(String teamId, String slackUserId, String normalizedEmail) {
        Optional<User> linked = userRepository.findBySlackIdentity(teamId, slackUserId);
        if (linked.isPresent()) {
            User user = linked.get();
            if (!userRepository.isActive(user.id())) {
                throw new AuthException(HttpStatus.UNAUTHORIZED, INVALID_REFRESH);
            }
            return issueTokens(user);
        }

        User user = userRepository.findByEmail(normalizedEmail)
                .orElseThrow(() -> new AuthException(HttpStatus.FORBIDDEN, "HR에 사전 등록되지 않은 계정입니다."));
        if (!userRepository.isActive(user.id())) {
            throw new AuthException(HttpStatus.UNAUTHORIZED, INVALID_REFRESH);
        }
        if (user.slackUserId() != null) {
            throw new AuthException(HttpStatus.CONFLICT, SLACK_CONFLICT);
        }

        int updated = userRepository.linkSlackIdentity(user.id(), teamId, slackUserId);
        if (updated == 0) {
            User refreshed = userRepository.findById(user.id())
                    .filter(found -> userRepository.isActive(found.id()))
                    .orElseThrow(() -> new AuthException(HttpStatus.UNAUTHORIZED, INVALID_REFRESH));
            if (teamId.equals(refreshed.slackTeamId()) && slackUserId.equals(refreshed.slackUserId())) {
                return issueTokens(refreshed);
            }
            throw new AuthException(HttpStatus.CONFLICT, SLACK_CONFLICT);
        }
        User updatedUser = new User(
                user.id(), user.email(), user.passwordHash(), user.name(), user.role(), user.employeeId(), teamId, slackUserId);
        return issueTokens(updatedUser);
    }

    private TokenResponse resolveAfterSlackLinkConflict(String teamId, String slackUserId, String normalizedEmail) {
        User linked = userRepository.findBySlackIdentity(teamId, slackUserId)
                .filter(found -> normalizedEmail.equals(found.email()) && userRepository.isActive(found.id()))
                .orElseThrow(() -> new AuthException(HttpStatus.CONFLICT, SLACK_CONFLICT));
        return issueTokens(linked);
    }

    private void checkAllowedDomain(String normalizedEmail) {
        if (!properties.allowedEmailDomains().contains(EmailAddresses.domainOf(normalizedEmail))) {
            throw new AuthException(HttpStatus.BAD_REQUEST, "가입할 수 없는 이메일 도메인입니다.");
        }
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

        // 역할·구성원 ID는 DB에서 다시 읽으므로 HR이 바꾼 역할이 새 Access 토큰에 반영된다.
        User user = userRepository.findById(stored.userId())
                .filter(found -> userRepository.isActive(found.id()))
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
                UserResponse.from(user, userRepository.findCurrentTeam(user.employeeId()).orElse(null)));
    }

    private static String normalize(String email) {
        return EmailAddresses.normalize(email);
    }

    private static String normalizeEmployeeId(String employeeId) {
        if (employeeId == null) {
            return null;
        }
        String trimmed = employeeId.trim();
        return trimmed.isEmpty() ? null : trimmed;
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
