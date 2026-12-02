package com.jevra.server.service;

import java.util.List;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** 팀장이 지금 맡은 팀의 현재 팀원 (팀 결정 11·12). */
@Repository
public class TeamMemberRepository {
    private final JdbcClient jdbc;

    public TeamMemberRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /**
     * 팀을 여러 개 맡았으면 모든 팀의 팀원을 합친다. 팀장 본인은 넣지 않는다.
     * 유효한 현재 소속 행만 본다. {@code employee.current_team_id}는 표시용 캐시라 쓰지 않는다.
     */
    public List<String> currentMembers(String leaderEmployeeId) {
        return jdbc.sql("""
                        SELECT DISTINCT om.employee_id
                        FROM team t
                        JOIN organization_membership om
                          ON om.team_id = t.id
                         AND om.is_current = TRUE
                         AND om.is_active = TRUE
                        WHERE t.leader_employee_id = :leader
                          AND om.employee_id <> :leader
                        ORDER BY om.employee_id
                        """)
                .param("leader", leaderEmployeeId)
                .query(String.class)
                .list();
    }
}
