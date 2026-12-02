package com.jevra.server.standard.dto;

import com.jevra.server.standard.StandardEntityType;
import java.util.Map;

/** API-010 표준 엔티티 단건 상세 응답. */
public record StandardEntityDetailResponse(
        StandardEntityType type,
        String standardId,
        String name,
        Map<String, Object> attributes,
        long activeAliasCount
) {
}
