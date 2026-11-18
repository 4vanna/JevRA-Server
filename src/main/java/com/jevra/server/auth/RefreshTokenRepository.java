package com.jevra.server.auth;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.Optional;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** Refresh 토큰은 원문이 아니라 SHA-256 해시만 저장한다. DB가 유출돼도 토큰을 바로 쓸 수 없게 하기 위함. */
@Repository
public class RefreshTokenRepository {

    public record StoredRefreshToken(long id, long userId, Instant expiresAt, boolean revoked) {
    }

    private final JdbcClient jdbcClient;

    public RefreshTokenRepository(JdbcClient jdbcClient) {
        this.jdbcClient = jdbcClient;
    }

    public void save(long userId, String tokenHash, Instant expiresAt) {
        jdbcClient.sql("INSERT INTO refresh_tokens (user_id, token_hash, expires_at) VALUES (?, ?, ?)")
                .params(userId, tokenHash, Timestamp.from(expiresAt))
                .update();
    }

    public Optional<StoredRefreshToken> findByHash(String tokenHash) {
        return jdbcClient.sql("SELECT id, user_id, expires_at, revoked FROM refresh_tokens WHERE token_hash = ?")
                .param(tokenHash)
                .query((rs, rowNum) -> new StoredRefreshToken(
                        rs.getLong("id"),
                        rs.getLong("user_id"),
                        rs.getTimestamp("expires_at").toInstant(),
                        rs.getBoolean("revoked")))
                .optional();
    }

    /** 아직 사용되지 않은 토큰만 폐기한다. 폐기한 행 수(0 또는 1)를 돌려준다. */
    public int revokeIfActive(long id) {
        return jdbcClient.sql("UPDATE refresh_tokens SET revoked = TRUE WHERE id = ? AND revoked = FALSE")
                .param(id)
                .update();
    }

    public void revokeAllForUser(long userId) {
        jdbcClient.sql("UPDATE refresh_tokens SET revoked = TRUE WHERE user_id = ? AND revoked = FALSE")
                .param(userId)
                .update();
    }
}
