package com.jevra.server.standard.dto;

import com.jevra.server.standard.StandardEntityType;
import java.util.List;

/** API-012 표준 엔티티별 별칭 목록 응답. */
public record AliasListResponse(
        StandardEntityType type,
        String standardId,
        List<AliasItem> items
) {
}
