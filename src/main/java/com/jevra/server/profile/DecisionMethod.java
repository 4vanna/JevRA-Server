package com.jevra.server.profile;

import com.jevra.server.ai.dto.AiDecisionBy;

/** {@code decision_log.method} 정규화 판정 방식 (ERD v3.4). */
public enum DecisionMethod {
    ALIAS,
    RULE,
    JEV,
    JEV_RETRY,
    ERROR,
    HR;

    public static DecisionMethod fromAiDecisionBy(AiDecisionBy by) {
        if (by == null) {
            throw new IllegalArgumentException("AI 판정 방식(by)이 비어 있습니다.");
        }
        return switch (by) {
            case ALIAS -> ALIAS;
            case RULE -> RULE;
            case JEV -> JEV;
            case JEV_RETRY -> JEV_RETRY;
            case ERROR -> ERROR;
        };
    }
}
