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
            rs.getString("employee_id"),
            rs.getString("slack_team_id"),
            rs.getString("slack_user_id")
    );

    private static final String COLUMNS =
            "id, email, password_hash, name, role, employee_id, slack_team_id, slack_user_id";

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

    public Optional<User> findBySlackIdentity(String slackTeamId, String slackUserId) {
        return jdbcClient.sql("SELECT " + COLUMNS + " FROM users WHERE slack_team_id = ? AND slack_user_id = ?")
                .params(slackTeamId, slackUserId)
                .query(ROW_MAPPER)
                .optional();
    }

    /** 아직 Slack 계정이 연결되지 않은 활성 사용자에게 최초 1회 Slack 식별자를 저장한다. */
    public int linkSlackIdentity(long userId, String slackTeamId, String slackUserId) {
        return jdbcClient.sql("""
                        UPDATE users
                        SET slack_team_id = ?, slack_user_id = ?
                        WHERE id = ? AND is_active = TRUE AND slack_user_id IS NULL
                        """)
                .params(slackTeamId, slackUserId, userId)
                .update();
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

    private static final String AUTO_EMPLOYEE_ID_PATTERN = "^V[1-9][0-9]{2,}$";
    private static final long AUTO_EMPLOYEE_ID_START = 201L;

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

    /** 트랜잭션 단위 advisory lock으로 동시 회원가입 시 사번 자동 발급과 명시적 V### 가입 경합을 직렬화한다. */
    public void lockEmployeeIdAllocation() {
        jdbcClient.sql("SELECT pg_advisory_xact_lock(hashtext('jevra_employee_id_alloc'))")
                .query((rs, rowNum) -> 1)
                .single();
    }

    /**
     * {@code V201}부터 시작해 {@code employee}·{@code users}(소프트 삭제 포함) 어디에도 없는 가장 작은
     * {@code V###} 사번을 발급하고 {@code employee} 기본 행을 생성한다.
     * 호출자는 같은 트랜잭션 안에서 {@link #lockEmployeeIdAllocation()}을 먼저 호출해야 한다.
     */
    public String allocateAndCreateEmployee(String displayName) {
        Long nextSeq = jdbcClient.sql("""
                        SELECT s
                        FROM generate_series(
                            CAST(? AS BIGINT),
                            CAST(? AS BIGINT) + (SELECT COUNT(*) FROM employee) + (SELECT COUNT(*) FROM users)
                        ) AS s
                        WHERE NOT EXISTS (SELECT 1 FROM employee WHERE id = 'V' || s)
                          AND NOT EXISTS (SELECT 1 FROM users WHERE employee_id = 'V' || s)
                        ORDER BY s
                        LIMIT 1
                        """)
                .params(AUTO_EMPLOYEE_ID_START, AUTO_EMPLOYEE_ID_START)
                .query(Long.class)
                .single();
        String employeeId = "V" + nextSeq;
        jdbcClient.sql("INSERT INTO employee (id, display_name) VALUES (?, ?)")
                .params(employeeId, displayName)
                .update();
        return employeeId;
    }

    public static boolean isSequentialEmployeeId(String employeeId) {
        return employeeId != null && employeeId.matches(AUTO_EMPLOYEE_ID_PATTERN);
    }
}
