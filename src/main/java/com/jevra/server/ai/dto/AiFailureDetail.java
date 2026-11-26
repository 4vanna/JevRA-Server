package com.jevra.server.ai.dto;

import com.fasterxml.jackson.annotation.JsonIgnore;
import jakarta.validation.constraints.NotBlank;

/**
 * AI 서버 오류 응답({@code 400}/{@code 422}/{@code 500})의 {@code error} 상세 객체.
 *
 * <p>{@code 400 INVALID_INPUT}은 {@code stage}가 생략되며({@code null}),
 * {@code 422 PARSE_FAILED}는 {@code stage = parse},
 * {@code 500 STAGE_FAILED}는 실패한 파이프라인 단계가 포함된다.
 */
public record AiFailureDetail(
        @NotBlank String code,
        @NotBlank String message,
        AiProcessingStage stage
) {

    @JsonIgnore
    public boolean isRetryable() {
        if ("INVALID_INPUT".equals(code) || "PARSE_FAILED".equals(code)) {
            return false;
        }
        return stage == null || stage.isRetryableByDefault();
    }
}
