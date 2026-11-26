package com.jevra.server.ai.dto;

import com.fasterxml.jackson.annotation.JsonIgnore;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import java.util.List;
import java.util.Map;

/**
 * JevRA-AI 정규화 결과 본문 ({@code POST /api/v1/normalize}의 {@code normalized} 객체).
 */
public record AiNormalizedPayload(
        @NotNull Map<AiMentionStatus, @NotNull @Min(0) Integer> summary,
        @NotNull List<@NotNull @Valid AiNormalizedMention> mentions
) {

    @JsonIgnore
    public int countOf(AiMentionStatus status) {
        if (summary == null || status == null) {
            return 0;
        }
        return summary.getOrDefault(status, 0);
    }

    @JsonIgnore
    public boolean hasPendingHrReview() {
        if (countOf(AiMentionStatus.HR) > 0) {
            return true;
        }
        return mentions != null && mentions.stream().anyMatch(m -> m.status() == AiMentionStatus.HR);
    }
}
