package com.jevra.server.auth;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.Optional;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** 이메일 인증코드. 이메일당 한 행만 두고, 코드는 원문이 아니라 SHA-256 해시로 저장한다. */
@Repository
public class EmailVerificationRepository {

    /**
     * @param verifiedAt 코드가 맞아 인증이 끝난 시각. 아직 인증 전이면 null.
     * @param sentAt     코드를 보낸 시각. 재발송 대기 시간 계산에 쓴다.
     */
    public record StoredVerification(
            String email,
            String codeHash,
            Instant expiresAt,
            int attempts,
            Instant verifiedAt,
            Instant sentAt
    ) {
    }

    private final JdbcClient jdbcClient;

    public EmailVerificationRepository(JdbcClient jdbcClient) {
        this.jdbcClient = jdbcClient;
    }

    public Optional<StoredVerification> findByEmail(String email) {
        return jdbcClient.sql("""
                        SELECT email, code_hash, expires_at, attempts, verified_at, sent_at
                        FROM email_verifications WHERE email = ?
                        """)
                .param(email)
                .query((rs, rowNum) -> {
                    Timestamp verifiedAt = rs.getTimestamp("verified_at");
                    return new StoredVerification(
                            rs.getString("email"),
                            rs.getString("code_hash"),
                            rs.getTimestamp("expires_at").toInstant(),
                            rs.getInt("attempts"),
                            verifiedAt != null ? verifiedAt.toInstant() : null,
                            rs.getTimestamp("sent_at").toInstant());
                })
                .optional();
    }

    public void insert(String email, String codeHash, Instant expiresAt, Instant sentAt) {
        jdbcClient.sql("""
                        INSERT INTO email_verifications (email, code_hash, expires_at, sent_at)
                        VALUES (?, ?, ?, ?)
                        """)
                .params(email, codeHash, Timestamp.from(expiresAt), Timestamp.from(sentAt))
                .update();
    }

    public void increaseAttempts(String email) {
        jdbcClient.sql("UPDATE email_verifications SET attempts = attempts + 1 WHERE email = ?")
                .param(email)
                .update();
    }

    public void markVerified(String email, Instant verifiedAt) {
        jdbcClient.sql("UPDATE email_verifications SET verified_at = ? WHERE email = ?")
                .params(Timestamp.from(verifiedAt), email)
                .update();
    }

    public void deleteByEmail(String email) {
        jdbcClient.sql("DELETE FROM email_verifications WHERE email = ?")
                .param(email)
                .update();
    }
}
