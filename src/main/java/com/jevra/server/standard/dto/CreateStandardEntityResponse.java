package com.jevra.server.standard.dto;

import com.jevra.server.standard.StandardEntityType;
import java.util.Map;

/** API-011 신규 표준 엔티티 등록 응답. */
public record CreateStandardEntityResponse(
        StandardEntityType type,
        String standardId,
        String name,
        Map<String, Object> attributes,
        String catalogVersion
) {
}
