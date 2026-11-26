package com.jevra.server.ai.dto;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonValue;
import java.util.Arrays;

/**
 * AI 정규화 판정 주체. JSON의 소문자/하이픈 표기({@code jev-retry} 등)와 매핑한다.
 */
public enum AiDecisionBy {
    RULE("rule"),
    ALIAS("alias"),
    JEV("jev"),
    JEV_RETRY("jev-retry"),
    ERROR("error");

    private final String value;

    AiDecisionBy(String value) {
        this.value = value;
    }

    @JsonValue
    public String value() {
        return value;
    }

    @JsonCreator
    public static AiDecisionBy fromValue(String raw) {
        if (raw == null) {
            return null;
        }
        return Arrays.stream(values())
                .filter(candidate -> candidate.value.equals(raw))
                .findFirst()
                .orElseThrow(() -> new IllegalArgumentException("알 수 없는 판정 주체(by): " + raw));
    }
}
