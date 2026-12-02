package com.jevra.server.profile;

import com.jevra.server.ai.dto.AiMentionStatus;

/** {@code decision_log.status} 정규화 판정 상태 (ERD v3.4). */
public enum DecisionStatus {
    AUTO_CONFIRMED,
    REVIEW_REQUIRED,
    HR_CONFIRMED,
    EXCLUDED;

    public static DecisionStatus fromAiStatus(AiMentionStatus aiStatus) {
        if (aiStatus == null) {
            throw new IllegalArgumentException("AI 판정 상태(status)가 비어 있습니다.");
        }
        return switch (aiStatus) {
            case AUTO -> AUTO_CONFIRMED;
            case HR -> REVIEW_REQUIRED;
            case EXCLUDED -> EXCLUDED;
        };
    }
}
