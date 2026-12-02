package com.jevra.server.ai;

import com.jevra.server.ai.dto.AiProcessingStage;

/**
 * AI 정규화 호출({@code POST /api/v1/normalize}) 실패 예외.
 *
 * <p>{@code retryable}은 DB({@code processing_job.failure_retryable})에 기록되는 재시도 가능 여부이며,
 * {@code autoRetryable}은 같은 {@code processing_job} 안에서 자동 재시도를 수행할지 여부
 * (연결 실패·AI 5xx만 {@code true}, 타임아웃은 중복 LLM 호출 방지를 위해 {@code false})를 나타낸다.
 */
public class AiNormalizeException extends RuntimeException {

    private static final int MAX_MESSAGE_LENGTH = 1000;

    private final AiProcessingStage stage;
    private final String code;
    private final String userMessage;
    private final boolean retryable;
    private final boolean autoRetryable;

    public AiNormalizeException(
            AiProcessingStage stage,
            String code,
            String userMessage,
            boolean retryable,
            boolean autoRetryable,
            Throwable cause
    ) {
        super(code + ": " + userMessage, cause);
        this.stage = stage;
        this.code = (code == null || code.isBlank()) ? "AI_NORMALIZE_FAILED" : code.trim();
        this.userMessage = truncate(userMessage);
        this.retryable = retryable;
        this.autoRetryable = autoRetryable;
    }

    public static AiNormalizeException timeout(String message, Throwable cause) {
        return new AiNormalizeException(null, "AI_TIMEOUT", message, true, false, cause);
    }

    public static AiNormalizeException connectionFailed(String message, Throwable cause) {
        return new AiNormalizeException(null, "AI_CONNECTION_FAILED", message, true, true, cause);
    }

    public static AiNormalizeException invalidResponse(String message, Throwable cause) {
        return new AiNormalizeException(AiProcessingStage.OUTPUT, "INVALID_AI_RESPONSE", message, false, false, cause);
    }

    public AiProcessingStage getStage() {
        return stage;
    }

    public String getCode() {
        return code;
    }

    public String getUserMessage() {
        return userMessage;
    }

    public boolean isRetryable() {
        return retryable;
    }

    public boolean isAutoRetryable() {
        return autoRetryable;
    }

    private static String truncate(String message) {
        if (message == null || message.isBlank()) {
            return "AI 정규화 호출에 실패했습니다.";
        }
        String trimmed = message.trim();
        return trimmed.length() <= MAX_MESSAGE_LENGTH
                ? trimmed
                : trimmed.substring(0, MAX_MESSAGE_LENGTH);
    }
}
