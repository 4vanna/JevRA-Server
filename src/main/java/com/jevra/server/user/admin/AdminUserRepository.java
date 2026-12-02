package com.jevra.server.user.admin;

import com.jevra.server.user.Role;
import com.jevra.server.user.admin.dto.AdminUserItem;
import com.jevra.server.user.dto.NamedRef;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** HR 사용자 관리용 조회·변경. 계정({@code users})과 구성원({@code employee})·소속 이력을 함께 다룬다. */
@Repository
public class AdminUserRepository {

    /** 삭제되지 않은 계정 + 구성원의 현재 팀·대표 직무·직책. */
    private static final String SELECT_ITEM = """
            SELECT u.id, u.email, u.name, u.role, u.employee_id, u.created_at,
                   t.id AS team_id, t.name AS team_name,
                   j.id AS job_id, j.name AS job_name,
                   e.position
            FROM users u
            LEFT JOIN employee e ON e.id = u.employee_id
            LEFT JOIN team t ON t.id = e.current_team_id
            LEFT JOIN job j ON j.id = e.current_job_id
            """;

    private final JdbcClient jdbcClient;

    public AdminUserRepository(JdbcClient jdbcClient) {
        this.jdbcClient = jdbcClient;
    }

    public List<AdminUserItem> findActive(String q, Role role, String teamId, int page, int size) {
        List<Object> params = new ArrayList<>();
        String where = where(q, role, teamId, params);
        params.add(size);
        params.add((long) page * size);
        return jdbcClient.sql(SELECT_ITEM + where + " ORDER BY u.id LIMIT ? OFFSET ?")
                .params(params)
                .query(AdminUserRepository::item)
                .list();
    }

    public long countActive(String q, Role role, String teamId) {
        List<Object> params = new ArrayList<>();
        String where = where(q, role, teamId, params);
        return jdbcClient.sql("SELECT COUNT(*) FROM users u LEFT JOIN employee e ON e.id = u.employee_id" + where)
                .params(params)
                .query(Long.class)
                .single();
    }

    private static String where(String q, Role role, String teamId, List<Object> params) {
        StringBuilder sql = new StringBuilder(" WHERE u.is_active = TRUE");
        if (q != null && !q.isBlank()) {
            String like = "%" + q.trim().replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_") + "%";
            sql.append(" AND (u.name ILIKE ? OR u.email ILIKE ? OR COALESCE(u.employee_id, '') ILIKE ?)");
            params.add(like);
            params.add(like);
            params.add(like);
        }
        if (role != null) {
            sql.append(" AND u.role = ?");
            params.add(role.name());
        }
        if (teamId != null && !teamId.isBlank()) {
            sql.append(" AND e.current_team_id = ?");
            params.add(teamId.trim());
        }
        return sql.toString();
    }

    public Optional<AdminUserItem> findActiveItem(long userId) {
        return jdbcClient.sql(SELECT_ITEM + " WHERE u.id = ? AND u.is_active = TRUE")
                .param(userId)
                .query(AdminUserRepository::item)
                .optional();
    }

    /** 수정 대상 계정을 잠그고 현재 값을 읽는다. 삭제됐거나 없으면 비어 있다. */
    public Optional<Target> lockActive(long userId) {
        return jdbcClient.sql("SELECT id, role, employee_id, name FROM users WHERE id = ? AND is_active = TRUE FOR UPDATE")
                .param(userId)
                .query((rs, rowNum) -> new Target(
                        rs.getLong("id"), Role.valueOf(rs.getString("role")), rs.getString("employee_id"), rs.getString("name")))
                .optional();
    }

    /** 요청자가 현재도 활성 HR 계정인지 확인한다 (토큰 만료 전 강등·삭제된 HR 차단). */
    public boolean isActiveHr(long userId) {
        return Boolean.TRUE.equals(jdbcClient.sql(
                        "SELECT EXISTS (SELECT 1 FROM users WHERE id = ? AND is_active = TRUE AND role = 'HR')")
                .param(userId)
                .query(Boolean.class)
                .single());
    }

    /** 삭제 대상 계정을 잠그고 활성 여부와 구성원 ID를 읽는다. 계정이 없으면 비어 있다. */
    public Optional<DeleteTarget> lockForDelete(long userId) {
        return jdbcClient.sql("SELECT is_active, employee_id FROM users WHERE id = ? FOR UPDATE")
                .param(userId)
                .query((rs, rowNum) -> new DeleteTarget(rs.getBoolean("is_active"), rs.getString("employee_id")))
                .optional();
    }

    public void updateRole(long userId, Role role) {
        jdbcClient.sql("UPDATE users SET role = ? WHERE id = ?").params(role.name(), userId).update();
    }

    /** 구성원 행이 없으면 계정 이름으로 만든다 (직원 명단 적재 전에도 HR이 팀·직무를 지정할 수 있게). */
    public void ensureEmployee(String employeeId, String displayName) {
        jdbcClient.sql("INSERT INTO employee (id, display_name) VALUES (?, ?) ON CONFLICT (id) DO NOTHING")
                .params(employeeId, displayName)
                .update();
    }

    public Optional<String> currentTeamId(String employeeId) {
        return jdbcClient.sql("SELECT current_team_id FROM employee WHERE id = ?")
                .param(employeeId)
                .query((rs, rowNum) -> Optional.ofNullable(rs.getString(1)))
                .optional()
                .flatMap(team -> team);
    }

    public boolean teamExists(String teamId) {
        return exists("SELECT EXISTS (SELECT 1 FROM team WHERE id = ?)", teamId);
    }

    public boolean jobExists(String jobId) {
        return exists("SELECT EXISTS (SELECT 1 FROM job WHERE id = ?)", jobId);
    }

    private boolean exists(String sql, String id) {
        return Boolean.TRUE.equals(jdbcClient.sql(sql).param(id).query(Boolean.class).single());
    }

    /**
     * 현재 팀을 바꾼다: 지금 소속 행을 오늘 날짜로 끝내고, 새 팀이 있으면 오늘부터 시작하는 소속 행을 추가한다.
     * {@code teamId}가 null이면 팀 배정을 해제한다.
     */
    public void moveTeam(String employeeId, String teamId) {
        jdbcClient.sql("""
                        UPDATE organization_membership
                        SET is_current = FALSE, end_date = CURRENT_DATE
                        WHERE employee_id = ? AND is_current = TRUE AND is_active = TRUE
                        """)
                .param(employeeId)
                .update();
        if (teamId != null) {
            jdbcClient.sql("""
                            INSERT INTO organization_membership (id, employee_id, team_id, start_date, is_current, is_primary)
                            VALUES (?, ?, ?, CURRENT_DATE, TRUE, TRUE)
                            """)
                    .params("OM-" + UUID.randomUUID(), employeeId, teamId)
                    .update();
        }
        jdbcClient.sql("UPDATE employee SET current_team_id = ? WHERE id = ?").params(teamId, employeeId).update();
    }

    public void updateJob(String employeeId, String jobId) {
        jdbcClient.sql("UPDATE employee SET current_job_id = ? WHERE id = ?").params(jobId, employeeId).update();
    }

    public void updatePosition(String employeeId, String position) {
        jdbcClient.sql("UPDATE employee SET position = ? WHERE id = ?").params(position, employeeId).update();
    }

    /** 이 구성원을 {@code teamId}의 팀장으로 지정한다. 그 팀의 기존 팀장과 이 구성원의 다른 팀 팀장 지정은 해제된다. */
    public void assignLeader(String employeeId, String teamId) {
        clearLeader(employeeId);
        jdbcClient.sql("UPDATE team SET leader_employee_id = ? WHERE id = ?").params(employeeId, teamId).update();
    }

    /** 이 구성원이 팀장으로 지정된 팀에서 모두 해제한다. */
    public void clearLeader(String employeeId) {
        jdbcClient.sql("UPDATE team SET leader_employee_id = NULL WHERE leader_employee_id = ?").param(employeeId).update();
    }

    public void softDelete(long userId) {
        jdbcClient.sql("UPDATE users SET is_active = FALSE, deleted_at = NOW() WHERE id = ? AND is_active = TRUE")
                .param(userId)
                .update();
    }

    private static AdminUserItem item(ResultSet rs, int rowNum) throws SQLException {
        Timestamp createdAt = rs.getTimestamp("created_at");
        return new AdminUserItem(
                rs.getLong("id"),
                rs.getString("email"),
                rs.getString("name"),
                Role.valueOf(rs.getString("role")),
                rs.getString("employee_id"),
                ref(rs.getString("team_id"), rs.getString("team_name")),
                ref(rs.getString("job_id"), rs.getString("job_name")),
                rs.getString("position"),
                createdAt == null ? null : createdAt.toInstant());
    }

    private static NamedRef ref(String id, String name) {
        return id == null ? null : new NamedRef(id, name);
    }

    /** 수정 대상 계정의 현재 값. */
    public record Target(long userId, Role role, String employeeId, String name) {
    }

    /** 삭제 대상 계정의 활성 여부와 연결된 구성원 ID. */
    public record DeleteTarget(boolean active, String employeeId) {
    }
}
