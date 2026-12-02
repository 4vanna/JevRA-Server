package com.jevra.server.standard.dto;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.jevra.server.standard.StandardEntityType;
import java.math.BigDecimal;
import java.time.Instant;

/** API-012 별칭 항목 DTO. */
public record AliasItem(
        String aliasId,
        StandardEntityType entityType,
        String standardId,
        String aliasText,
        String lookupKey,
        String contextKey,
        String source,
        BigDecimal confidence,
        String decisionId,
        String clusterId,
        @JsonProperty("isActive") boolean isActive,
        Instant deactivatedAt,
        Instant createdAt
) {
}
