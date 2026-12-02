package com.jevra.server.standard.dto;

import com.jevra.server.standard.StandardEntityType;
import java.util.Map;

/** API-009 표준 엔티티 검색 목록 항목. */
public record StandardEntityItem(
        StandardEntityType type,
        String standardId,
        String name,
        Map<String, Object> attributes,
        long activeAliasCount
) {
}
