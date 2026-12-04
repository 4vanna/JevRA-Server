package com.jevra.server.standard;

import java.util.ArrayList;
import java.util.Collection;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/**
 * 표준 엔티티 ID 목록을 PostgreSQL 마스터 테이블에서 표준 이름으로 일괄 조회한다.
 * 챗봇 응답의 {@code names} 사전과 분포 집계 막대 라벨 생성에 사용한다.
 */
@Component
public class StandardNameResolver {
    private final JdbcClient jdbcClient;

    public StandardNameResolver(JdbcClient jdbcClient) {
        this.jdbcClient = jdbcClient;
    }

    /**
     * @param ids 표준 ID 모음 (예: S001, MS009, R01, C02, D01, J05, SS10 등)
     * @return 찾은 ID → 표준 이름 사전 (마스터에 없거나 형식이 맞지 않는 ID는 생략)
     */
    public Map<String, String> resolve(Collection<String> ids) {
        if (ids == null || ids.isEmpty()) {
            return Map.of();
        }
        var grouped = new EnumMap<StandardEntityType, List<String>>(StandardEntityType.class);
        var orderedUnique = new LinkedHashSet<String>();
        for (String raw : ids) {
            if (raw == null || raw.isBlank()) {
                continue;
            }
            String id = raw.strip();
            if (!orderedUnique.add(id)) {
                continue;
            }
            StandardEntityType type = detectType(id);
            if (type != null) {
                grouped.computeIfAbsent(type, ignored -> new ArrayList<>()).add(id);
            }
        }
        if (grouped.isEmpty()) {
            return Map.of();
        }
        var found = new LinkedHashMap<String, String>();
        for (var entry : grouped.entrySet()) {
            StandardEntityType type = entry.getKey();
            List<String> typeIds = entry.getValue();
            String nameColumn = type == StandardEntityType.MEMBER_SKILL ? "skill_name" : "name";
            String sql = "SELECT id, " + nameColumn + " AS name FROM " + type.tableName()
                    + " WHERE id IN (:ids)";
            jdbcClient.sql(sql)
                    .param("ids", typeIds)
                    .query((rs, rowNum) -> Map.entry(rs.getString("id"), rs.getString("name")))
                    .list()
                    .forEach(row -> {
                        if (row.getKey() != null && row.getValue() != null) {
                            found.put(row.getKey(), row.getValue());
                        }
                    });
        }
        var result = new LinkedHashMap<String, String>();
        for (String id : orderedUnique) {
            String name = found.get(id);
            if (name != null) {
                result.put(id, name);
            }
        }
        return Map.copyOf(result);
    }

    /**
     * 중첩된 Map/List 응답 구조에서 표준 엔티티 ID를 모두 추출해 표준 이름 사전으로 반환한다.
     */
    public Map<String, String> resolveFrom(Object... sources) {
        if (sources == null || sources.length == 0) {
            return Map.of();
        }
        var ids = new LinkedHashSet<String>();
        for (Object source : sources) {
            collectIds(source, ids);
        }
        return resolve(ids);
    }

    private static void collectIds(Object value, LinkedHashSet<String> sink) {
        if (value == null) {
            return;
        }
        if (value instanceof String raw) {
            String trimmed = raw.strip();
            if (!trimmed.isEmpty() && detectType(trimmed) != null) {
                sink.add(trimmed);
            }
            return;
        }
        if (value instanceof Map<?, ?> map) {
            for (Object entryValue : map.values()) {
                collectIds(entryValue, sink);
            }
            return;
        }
        if (value instanceof Iterable<?> iterable) {
            for (Object item : iterable) {
                collectIds(item, sink);
            }
        }
    }

    private static StandardEntityType detectType(String id) {
        for (StandardEntityType type : StandardEntityType.values()) {
            if (type.matchesIdFormat(id)) {
                return type;
            }
        }
        return null;
    }
}
