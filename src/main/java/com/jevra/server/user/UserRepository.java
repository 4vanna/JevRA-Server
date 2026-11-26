package com.jevra.server.user;

import java.util.Optional;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
public class UserRepository {

    private static final RowMapper<User> ROW_MAPPER = (rs, rowNum) -> new User(
            rs.getLong("id"),
            rs.getString("email"),
            rs.getString("password_hash"),
            rs.getString("name"),
            Role.valueOf(rs.getString("role")),
            rs.getString("google_id")
    );

    private static final String COLUMNS =
            "id, email, password_hash, name, role, google_id";

    private final JdbcClient jdbcClient;

    public UserRepository(JdbcClient jdbcClient) {
        this.jdbcClient = jdbcClient;
    }

    public Optional<User> findById(long id) {
        return jdbcClient.sql("SELECT " + COLUMNS + " FROM users WHERE id = ?")
                .param(id)
                .query(ROW_MAPPER)
                .optional();
    }

    public Optional<User> findByEmail(String email) {
        return jdbcClient.sql("SELECT " + COLUMNS + " FROM users WHERE email = ?")
                .param(email)
                .query(ROW_MAPPER)
                .optional();
    }

    public Optional<User> findByGoogleId(String googleId) {
        return jdbcClient.sql("SELECT " + COLUMNS + " FROM users WHERE google_id = ?")
                .param(googleId)
                .query(ROW_MAPPER)
                .optional();
    }

    /**
     * 사용자를 저장하고 저장된 행을 다시 읽어 돌려준다.
     * 이메일이 이미 있으면 DuplicateKeyException이 발생한다.
     */
    public User insert(String email, String passwordHash, String name, Role role) {
        return insert(email, passwordHash, name, role, null);
    }

    /** Google로 가입한 사용자는 passwordHash 없이 googleId와 함께 저장한다. */
    public User insert(String email, String passwordHash, String name, Role role, String googleId) {
        jdbcClient.sql("""
                        INSERT INTO users (email, password_hash, name, role, google_id)
                        VALUES (?, ?, ?, ?, ?)
                        """)
                .params(email, passwordHash, name, role.name(), googleId)
                .update();
        return findByEmail(email).orElseThrow();
    }

    /** 이메일로 가입한 기존 계정에 Google 계정을 연결한다. */
    public void linkGoogleId(long userId, String googleId) {
        jdbcClient.sql("UPDATE users SET google_id = ? WHERE id = ?")
                .params(googleId, userId)
                .update();
    }
}