package com.jevra.server.ai;

import com.jevra.server.ai.dto.AiNormalizeResponse;
import java.util.Objects;

/**
 * AI 정규화 호출 성공 결과.
 *
 * @param response      역직렬화 및 검증이 완료된 AI-001 응답 DTO
 * @param payloadSha256 응답 JSON 원문(UTF-8)의 SHA-256 16진수 해시 (64자)
 */
public record AiNormalizeResult(
        AiNormalizeResponse response,
        String payloadSha256
) {
    public AiNormalizeResult {
        Objects.requireNonNull(response, "response must not be null");
    }
}
