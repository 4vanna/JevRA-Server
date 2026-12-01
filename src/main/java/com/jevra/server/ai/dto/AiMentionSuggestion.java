package com.jevra.server.ai.dto;

import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;

/**
 * HR 검토 건에 대해 AI가 추천하는 표준 후보 (AI-001 camelCase 계약).
 */
public record AiMentionSuggestion(
        @NotBlank String standardId,
        @NotBlank String name,
        @NotNull @DecimalMin("0.0") @DecimalMax("1.0") Double probability
) {
}
