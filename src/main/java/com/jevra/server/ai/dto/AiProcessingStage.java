package com.jevra.server.ai.dto;

import com.fasterxml.jackson.annotation.JsonCreator;
import java.util.Locale;

/**
 * AI 경력 처리 파이프라인 단계.
 *
 * <p>JevRA-AI {@code StageError.stage}({@code parse}, {@code preprocess}, {@code judge},
 * {@code retry}, {@code output})와 대문자 표기를 모두 수용한다.
 * {@code PARSE} 단계 실패는 파일 수정 재업로드가 필요하며({@code retryable = false}),
 * 그 외 단계 실패는 재시도 대상으로 안내한다.
 */
public enum AiProcessingStage {
    PARSE,
    PREPROCESS,
    JUDGE,
    RETRY,
    OUTPUT,
    NORMALIZE,
    SAVE;

    @JsonCreator
    public static AiProcessingStage fromValue(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        return AiProcessingStage.valueOf(raw.trim().toUpperCase(Locale.ROOT));
    }

    public boolean isRetryableByDefault() {
        return this != PARSE;
    }
}
