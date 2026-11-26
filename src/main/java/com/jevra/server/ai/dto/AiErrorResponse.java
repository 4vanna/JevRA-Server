package com.jevra.server.ai.dto;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;

/**
 * AI 서버 HTTP 오류 응답 래퍼 ({@code {"error": {"code", "message", "stage?"}}}).
 */
public record AiErrorResponse(
        @NotNull @Valid AiFailureDetail error
) {
}
