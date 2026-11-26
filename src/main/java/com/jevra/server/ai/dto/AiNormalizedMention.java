package com.jevra.server.ai.dto;

import com.fasterxml.jackson.annotation.JsonIgnore;
import jakarta.validation.Valid;
import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import java.util.List;

/**
 * JevRA-AI 정규화 결과의 mention 항목 (AI-001 camelCase 계약).
 *
 * <p>{@code fragmentIndex}와 {@code modelVersion}은 mention 단위 감사 필드를 그대로 수용한다
 * ({@code rule}·{@code alias}·{@code error} 판정은 {@code modelVersion}이 {@code null}).
 */
public record AiNormalizedMention(
        @NotBlank String mentionId,
        @NotBlank String rowId,
        @NotNull AiEntityType type,
        @NotBlank String sourceField,
        @Min(0) Integer fragmentIndex,
        @NotNull String raw,
        @NotNull AiMentionStatus status,
        String standardId,
        String standardName,
        AiHrReason hrReason,
        @NotNull List<@NotNull @Valid AiMentionSuggestion> suggestions,
        @NotNull @DecimalMin("0.0") @DecimalMax("1.0") Double confidence,
        @NotNull AiDecisionBy by,
        String modelVersion,
        String reason
) {

    @JsonIgnore
    @AssertTrue(message = "AUTO 판정에는 standardId와 standardName이 모두 필요합니다.")
    public boolean isAutoStandardPresent() {
        if (status != AiMentionStatus.AUTO) {
            return true;
        }
        return standardId != null && !standardId.isBlank()
                && standardName != null && !standardName.isBlank();
    }

    @JsonIgnore
    @AssertTrue(message = "HR 검토 판정에는 hrReason이 필요합니다.")
    public boolean isHrReasonPresent() {
        if (status != AiMentionStatus.HR) {
            return true;
        }
        return hrReason != null;
    }
}
