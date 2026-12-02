package com.jevra.server.standard;

import com.jevra.server.standard.dto.AliasItem;
import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** {@code entity_alias} 테이블 접근 저장소. */
@Repository
public class EntityAliasRepository {

    private static final String COLUMNS = """
            id, entity_type, standard_id, alias_text, lookup_key, context_key,
            source, confidence, decision_id, cluster_id, is_active, deactivated_at, created_at
            """;

    private final JdbcClient jdbcClient;

    public EntityAliasRepository(JdbcClient jdbcClient) {
        this.jdbcClient = jdbcClient;
    }

    public List<AliasItem> findByTarget(StandardEntityType type, String standardId, boolean includeInactive) {
        String sql = "SELECT " + COLUMNS + " FROM entity_alias WHERE entity_type = ? AND standard_id = ?"
                + (includeInactive ? "" : " AND is_active = TRUE")
                + " ORDER BY is_active DESC, created_at DESC, id ASC";
        return jdbcClient.sql(sql)
                .params(type.name(), standardId)
                .query(EntityAliasRepository::mapRow)
                .list();
    }

    public Optional<AliasItem> findById(String aliasId) {
        return jdbcClient.sql("SELECT " + COLUMNS + " FROM entity_alias WHERE id = ?")
                .param(aliasId)
                .query(EntityAliasRepository::mapRow)
                .optional();
    }

    public boolean existsActiveLookupKey(StandardEntityType type, String lookupKey, String contextKey) {
        Boolean exists = jdbcClient.sql("""
                SELECT EXISTS (
                    SELECT 1
                    FROM entity_alias
                    WHERE entity_type = ? AND lookup_key = ? AND context_key = ? AND is_active = TRUE
                )
                """)
                .params(type.name(), lookupKey, contextKey)
                .query(Boolean.class)
                .single();
        return Boolean.TRUE.equals(exists);
    }

    /**
     * API-013(#63·#64 연계): {@code decision_id}가 동일 {@code (entity_type, standard_id)}의
     * {@code HR_CONFIRMED} 판정으로 {@code decision_log}에 실존하는지 검증한다.
     */
    public boolean existsConfirmedDecision(String decisionId, StandardEntityType type, String standardId) {
        Boolean exists = jdbcClient.sql("""
                SELECT EXISTS (
                    SELECT 1
                    FROM decision_log
                    WHERE id = ?
                      AND status = 'HR_CONFIRMED'
                      AND entity_type = ?
                      AND standard_id = ?
                )
                """)
                .params(decisionId, type.name(), standardId)
                .query(Boolean.class)
                .single();
        return Boolean.TRUE.equals(exists);
    }

    public AliasItem insert(
            String id,
            StandardEntityType type,
            String standardId,
            String aliasText,
            String lookupKey,
            String contextKey,
            String source,
            BigDecimal confidence,
            String decisionId,
            String clusterId
    ) {
        return jdbcClient.sql("""
                INSERT INTO entity_alias (
                    id, entity_type, standard_id, alias_text, lookup_key, context_key,
                    source, confidence, decision_id, cluster_id, is_active
                )
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, TRUE)
                RETURNING\s""" + COLUMNS)
                .params(id, type.name(), standardId, aliasText, lookupKey, contextKey,
                        source, confidence, decisionId, clusterId)
                .query(EntityAliasRepository::mapRow)
                .single();
    }

    /** 활성 상태였던 별칭을 비활성화한다. 실제로 상태가 변경되었으면 true를 반환한다. */
    public boolean deactivate(String aliasId) {
        int updated = jdbcClient.sql("""
                UPDATE entity_alias
                SET is_active = FALSE, deactivated_at = COALESCE(deactivated_at, NOW())
                WHERE id = ? AND is_active = TRUE
                """)
                .param(aliasId)
                .update();
        return updated > 0;
    }

    private static AliasItem mapRow(ResultSet rs, int rowNum) throws SQLException {
        return new AliasItem(
                rs.getString("id"),
                StandardEntityType.valueOf(rs.getString("entity_type")),
                rs.getString("standard_id"),
                rs.getString("alias_text"),
                rs.getString("lookup_key"),
                rs.getString("context_key"),
                rs.getString("source"),
                rs.getBigDecimal("confidence"),
                rs.getString("decision_id"),
                rs.getString("cluster_id"),
                rs.getBoolean("is_active"),
                toInstant(rs.getTimestamp("deactivated_at")),
                toInstant(rs.getTimestamp("created_at"))
        );
    }

    private static Instant toInstant(Timestamp timestamp) {
        return timestamp == null ? null : timestamp.toInstant();
    }
}
