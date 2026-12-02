package com.jevra.server.user;

import com.jevra.server.user.dto.NamedRef;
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
            rs.getString("employee_id")
    );

    private static final String COLUMNS =
            "id, email, password_hash, name, role, employee_id";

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

    public Optional<User> findByEmployeeId(String employeeId) {
        return jdbcClient.sql("SELECT " + COLUMNS + " FROM users WHERE employee_id = ?")
                .param(employeeId)
                .query(ROW_MAPPER)
                .optional();
    }

    /** HR이 삭제(소프트 삭제)하지 않은 계정인지. 없는 계정이면 false. */
    public boolean isActive(long id) {
        return jdbcClient.sql("SELECT is_active FROM users WHERE id = ?")
                .param(id)
                .query(Boolean.class)
                .optional()
                .orElse(false);
    }

    /** 구성원의 현재 팀 ({@code employee.current_team_id}). 구성원 ID가 없거나 팀 미배정이면 비어 있다. */
    public Optional<NamedRef> findCurrentTeam(String employeeId) {
        if (employeeId == null) {
            return Optional.empty();
        }
        return jdbcClient.sql("""
                        SELECT t.id, t.name
                        FROM employee e
                        JOIN team t ON t.id = e.current_team_id
                        WHERE e.id = ?
                        """)
                .param(employeeId)
                .query((rs, rowNum) -> new NamedRef(rs.getString("id"), rs.getString("name")))
                .optional();
    }

    /**
     * 사용자를 저장하고 저장된 행을 다시 읽어 돌려준다.
     * 이메일이나 구성원 ID가 이미 있으면 DuplicateKeyException이 발생한다.
     */
    public User insert(String email, String passwordHash, String name, Role role) {
        return insert(email, passwordHash, name, role, null);
    }

    public User insert(String email, String passwordHash, String name, Role role, String employeeId) {
        jdbcClient.sql("""
                        INSERT INTO users (email, password_hash, name, role, employee_id)
                        VALUES (?, ?, ?, ?, ?)
                        """)
                .params(email, passwordHash, name, role.name(), employeeId)
                .update();
        return findByEmail(email).orElseThrow();
    }
}