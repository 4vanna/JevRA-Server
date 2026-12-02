package com.jevra.server.standard;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/**
 * 다형적 {@code (entity_type, standard_id)} 참조의 마스터 실존 검증기.
 *
 * <p>PostgreSQL에서 단일 FK로 강제할 수 없는 다형적 참조({@code entity_alias},
 * {@code decision_log}, {@code review_cluster} 등)를 서비스 레이어에서 공통 검증한다.
 */
@Component
public class StandardEntityValidator {

    private final JdbcClient jdbcClient;

    public StandardEntityValidator(JdbcClient jdbcClient) {
        this.jdbcClient = jdbcClient;
    }

    public boolean exists(StandardEntityType type, String standardId) {
        if (type == null || standardId == null || standardId.isBlank()) {
            return false;
        }
        if (!type.matchesIdFormat(standardId)) {
            return false;
        }
        // 테이블 이름은 enum 고정 상수만 사용하므로 SQL 인젝션 위험이 없다.
        String sql = "SELECT EXISTS (SELECT 1 FROM " + type.tableName() + " WHERE id = ?)";
        Boolean found = jdbcClient.sql(sql)
                .param(standardId)
                .query(Boolean.class)
                .single();
        return Boolean.TRUE.equals(found);
    }

    public void requireExists(StandardEntityType type, String standardId) {
        if (standardId == null || standardId.isBlank()) {
            throw StandardEntityException.badRequest("INVALID_STANDARD_ID", "standardId가 필요합니다.");
        }
        if (!type.matchesIdFormat(standardId)) {
            throw StandardEntityException.badRequest(
                    "INVALID_STANDARD_ID",
                    type.name() + " 유형의 standardId 형식이 올바르지 않습니다: " + standardId
            );
        }
        if (!exists(type, standardId)) {
            throw StandardEntityException.notFound(
                    "STANDARD_ENTITY_NOT_FOUND",
                    "존재하지 않는 표준 엔티티입니다: " + type.name() + "/" + standardId
            );
        }
    }
}
