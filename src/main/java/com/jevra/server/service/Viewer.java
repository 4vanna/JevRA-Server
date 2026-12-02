package com.jevra.server.service;

import com.jevra.server.user.Role;
import org.springframework.security.oauth2.jwt.Jwt;

/**
 * 검색하는 로그인 사용자. 조회 범위를 정할 때 쓴다.
 *
 * @param role       토큰의 역할. 없거나 모르는 역할이면 null
 * @param employeeId 계정에 연결된 구성원 ID. 연결되지 않았으면 null
 */
public record Viewer(Role role, String employeeId) {
    public static final Viewer NONE = new Viewer(null, null);

    public static Viewer from(Jwt jwt) {
        if (jwt == null) {
            return NONE;
        }
        return new Viewer(role(jwt.getClaimAsString("role")), blankToNull(jwt.getClaimAsString("employeeId")));
    }

    /** 팀을 맡을 수 있는 사용자. 실제로 맡은 팀이 있는지는 DB에서 확인한다. */
    public boolean isTeamLead() {
        return role == Role.TEAM_LEAD && employeeId != null;
    }

    private static Role role(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        try {
            return Role.valueOf(value.strip());
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value.strip();
    }
}
