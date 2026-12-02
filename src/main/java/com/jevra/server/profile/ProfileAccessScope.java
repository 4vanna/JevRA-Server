package com.jevra.server.profile;

import com.jevra.server.user.Role;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.stereotype.Component;

/**
 * 역할·소속 기반 구성원 조회 범위 판별기.
 *
 * <ul>
 *   <li>{@code HR}, {@code PM}: 전사 조회</li>
 *   <li>{@code TEAM_LEAD}: {@code team.leader_employee_id}가 본인인 팀의 현재 유효 {@code organization_membership} 구성원 + 본인</li>
 *   <li>{@code EMPLOYEE}: 본인만</li>
 * </ul>
 */
@Component
public class ProfileAccessScope {

    private final JdbcClient jdbcClient;

    public ProfileAccessScope(JdbcClient jdbcClient) {
        this.jdbcClient = jdbcClient;
    }

    public Scope resolve(Jwt jwt) {
        Role role = extractRole(jwt);
        String employeeId = extractEmployeeId(jwt);
        return resolve(role, employeeId);
    }

    public Scope resolve(Role role, String employeeId) {
        if (role == Role.HR || role == Role.PM) {
            return Scope.all();
        }
        if (role == Role.EMPLOYEE) {
            return employeeId == null ? Scope.none() : Scope.of(Set.of(employeeId));
        }
        // TEAM_LEAD: 본인이 팀장인 팀의 현재 활성 소속 구성원 + 본인
        if (employeeId == null) {
            return Scope.none();
        }
        List<String> members = jdbcClient.sql("""
                SELECT DISTINCT om.employee_id
                FROM team t
                JOIN organization_membership om
                  ON om.team_id = t.id
                 AND om.is_current = TRUE
                 AND om.is_active = TRUE
                WHERE t.leader_employee_id = ?
                """)
                .param(employeeId)
                .query(String.class)
                .list();
        Set<String> allowed = new LinkedHashSet<>(members);
        allowed.add(employeeId);
        return Scope.of(allowed);
    }

    public static Role extractRole(Jwt jwt) {
        String raw = jwt.getClaimAsString("role");
        if (raw == null || raw.isBlank()) {
            throw ProfileFileException.forbidden("토큰에 역할 정보가 없습니다.");
        }
        try {
            return Role.valueOf(raw.trim());
        } catch (IllegalArgumentException e) {
            throw ProfileFileException.forbidden("알 수 없는 역할입니다: " + raw);
        }
    }

    public static String extractEmployeeId(Jwt jwt) {
        String raw = jwt.getClaimAsString("employeeId");
        return (raw == null || raw.isBlank()) ? null : raw.trim();
    }

    public static long extractUserId(Jwt jwt) {
        try {
            return Long.parseLong(jwt.getSubject());
        } catch (NumberFormatException e) {
            throw ProfileFileException.forbidden("토큰 사용자 식별자가 올바르지 않습니다.");
        }
    }

    public record Scope(boolean unrestricted, Set<String> employeeIds) {
        public static Scope all() {
            return new Scope(true, Set.of());
        }

        public static Scope none() {
            return new Scope(false, Set.of());
        }

        public static Scope of(Set<String> ids) {
            return new Scope(false, Set.copyOf(ids));
        }

        public boolean isEmpty() {
            return !unrestricted && employeeIds.isEmpty();
        }

        public boolean allows(String employeeId) {
            return unrestricted || (employeeId != null && employeeIds.contains(employeeId));
        }
    }
}
