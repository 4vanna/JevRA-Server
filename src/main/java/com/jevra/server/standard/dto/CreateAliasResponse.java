package com.jevra.server.standard.dto;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.jevra.server.standard.StandardEntityType;
import java.math.BigDecimal;
import java.time.Instant;

/** API-013 별칭 추가 응답. */
public record CreateAliasResponse(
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
        Instant createdAt,
        String catalogVersion
) {
    public static CreateAliasResponse of(AliasItem alias, String catalogVersion) {
        return new CreateAliasResponse(
                alias.aliasId(),
                alias.entityType(),
                alias.standardId(),
                alias.aliasText(),
                alias.lookupKey(),
                alias.contextKey(),
                alias.source(),
                alias.confidence(),
                alias.decisionId(),
                alias.clusterId(),
                alias.isActive(),
                alias.deactivatedAt(),
                alias.createdAt(),
                catalogVersion
        );
    }
}
