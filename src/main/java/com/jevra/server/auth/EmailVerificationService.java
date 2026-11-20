package com.jevra.server.auth;

import com.jevra.server.auth.EmailVerificationRepository.StoredVerification;
import com.jevra.server.user.UserRepository;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.util.HexFormat;
import javax.sql.DataSource;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 회원가입 전 이메일 인증.
 * 1) sendCode: 도메인 검사 → 6자리 코드 생성·저장 → 메일 발송
 * 2) verify: 코드가 맞고 유효시간 안이면 인증 완료 표시
 * 3) requireVerified / consume: 회원가입 때 인증 여부를 확인하고, 가입이 끝나면 인증 기록을 지운다.
 */
@Service
public class EmailVerificationService {

    private enum VerifyResult { VERIFIED, WRONG_CODE }

    private final EmailVerificationRepository repository;
    private final UserRepository userRepository;
    private final VerificationMailSender mailSender;
    private final AuthProperties properties;
    private final TransactionTemplate tx;
    private final SecureRandom secureRandom = new SecureRandom();

    public EmailVerificationService(EmailVerificationRepository repository,
                                    UserRepository userRepository,
                                    VerificationMailSender mailSender,
                                    AuthProperties properties,
                                    DataSource dataSource) {
        this.repository = repository;
        this.userRepository = userRepository;
        this.mailSender = mailSender;
        this.properties = properties;
        // AuthService와 같은 이유로 DataSource 전용 트랜잭션을 쓴다 (Neo4j 트랜잭션 매니저 회피).
        this.tx = new TransactionTemplate(new DataSourceTransactionManager(dataSource));
    }

    public void sendCode(String rawEmail) {
        String email = EmailAddresses.normalize(rawEmail);
        checkAllowedDomain(email);

        String code = "%06d".formatted(secureRandom.nextInt(1_000_000));
        Instant now = Instant.now();

        tx.executeWithoutResult(status -> {
            if (userRepository.findByEmail(email).isPresent()) {
                throw new AuthException(HttpStatus.CONFLICT, "이미 가입된 이메일입니다.");
            }
            repository.findByEmail(email).ifPresent(previous -> {
                Instant retryAt = previous.sentAt().plus(properties.verificationResendCooldown());
                if (retryAt.isAfter(now)) {
                    long seconds = Math.max(1, Duration.between(now, retryAt).toSeconds());
                    throw new AuthException(HttpStatus.TOO_MANY_REQUESTS,
                            "인증코드는 " + seconds + "초 후에 다시 요청할 수 있습니다.");
                }
            });
            // 새 코드를 보내면 이전 코드와 시도 횟수는 초기화된다.
            repository.deleteByEmail(email);
            repository.insert(email, hash(code), now.plus(properties.verificationCodeTtl()), now);
        });

        // 메일 발송(네트워크)은 DB 트랜잭션 밖에서 한다. 실패하면 저장한 코드를 지워 바로 다시 요청할 수 있게 한다.
        try {
            mailSender.send(email, code, properties.verificationCodeTtl());
        } catch (RuntimeException e) {
            tx.executeWithoutResult(status -> repository.deleteByEmail(email));
            throw e;
        }
    }

    public void verify(String rawEmail, String code) {
        String email = EmailAddresses.normalize(rawEmail);
        VerifyResult result = tx.execute(status -> doVerify(email, code));
        // 틀린 횟수는 저장돼야 하므로, 트랜잭션이 커밋된 뒤에 오류를 던진다.
        if (result == VerifyResult.WRONG_CODE) {
            throw new AuthException(HttpStatus.BAD_REQUEST, "인증코드가 올바르지 않습니다.");
        }
    }

    private VerifyResult doVerify(String email, String code) {
        StoredVerification stored = repository.findByEmail(email)
                .orElseThrow(() -> new AuthException(HttpStatus.BAD_REQUEST, "인증코드를 먼저 요청해 주세요."));

        if (stored.verifiedAt() != null) {
            return VerifyResult.VERIFIED;
        }
        if (stored.attempts() >= properties.verificationMaxAttempts()) {
            throw new AuthException(HttpStatus.TOO_MANY_REQUESTS, "입력 횟수를 초과했습니다. 인증코드를 다시 요청해 주세요.");
        }
        if (stored.expiresAt().isBefore(Instant.now())) {
            throw new AuthException(HttpStatus.BAD_REQUEST, "인증코드가 만료되었습니다. 다시 요청해 주세요.");
        }

        byte[] expected = stored.codeHash().getBytes(StandardCharsets.UTF_8);
        byte[] actual = hash(code.trim()).getBytes(StandardCharsets.UTF_8);
        if (!MessageDigest.isEqual(expected, actual)) {
            repository.increaseAttempts(email);
            return VerifyResult.WRONG_CODE;
        }

        repository.markVerified(email, Instant.now());
        return VerifyResult.VERIFIED;
    }

    /** 회원가입 트랜잭션 안에서 호출한다. 인증을 마쳤고, 인증 후 허용 시간 안이어야 한다. */
    public void requireVerified(String email) {
        StoredVerification stored = repository.findByEmail(email)
                .filter(v -> v.verifiedAt() != null)
                .orElseThrow(() -> new AuthException(HttpStatus.FORBIDDEN, "이메일 인증을 먼저 완료해 주세요."));

        if (stored.verifiedAt().plus(properties.verifiedSignupWindow()).isBefore(Instant.now())) {
            throw new AuthException(HttpStatus.FORBIDDEN, "이메일 인증 시간이 지났습니다. 다시 인증해 주세요.");
        }
    }

    /** 가입이 끝난 뒤 인증 기록을 지운다. 회원가입 트랜잭션 안에서 호출한다. */
    public void consume(String email) {
        repository.deleteByEmail(email);
    }

    /** 허용 도메인 목록이 비어 있으면 모든 도메인을 허용한다(로컬 개발용). */
    public void checkAllowedDomain(String normalizedEmail) {
        if (properties.allowedEmailDomains().isEmpty()) {
            return;
        }
        if (!properties.allowedEmailDomains().contains(EmailAddresses.domainOf(normalizedEmail))) {
            throw new AuthException(HttpStatus.BAD_REQUEST, "가입할 수 없는 이메일 도메인입니다.");
        }
    }

    private static String hash(String value) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
