package com.jevra.server.review;

import com.fasterxml.jackson.annotation.JsonCreator;
import java.util.Locale;

/**
 * HR 검토 처리 동작 (#65, JEV-135).
 *
 * <p>이슈 #65 표기({@code APPROVE}, {@code OVERRIDE}, {@code NEW_STANDARD}, {@code EXCLUDE}, {@code WITHDRAW})와
 * API 기본 명세 v3.4 표기({@code CORRECT}, {@code REGISTER_NEW})를 모두 수용한다.
 */
public enum HrReviewAction {
    /** AI 후보/지정 표준 승인 확정. */
    APPROVE,
    /** 다른 기존 표준 엔티티로 정정 확정 (v3.4 별칭: {@code CORRECT}). */
    OVERRIDE,
    /** 신규 표준 엔티티 등록 후 확정 (v3.4 별칭: {@code REGISTER_NEW}). */
    NEW_STANDARD,
    /** 정규화 대상 밖 제외(반려) — 별칭 생성 없이 종결. */
    EXCLUDE,
    /** 기존 HR 확정/제외 판정을 철회해 검토 대기로 되돌리고 연관 별칭·공식 관계를 비활성화. */
    WITHDRAW;

    @JsonCreator
    public static HrReviewAction fromValue(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String normalized = raw.trim().toUpperCase(Locale.ROOT);
        return switch (normalized) {
            case "APPROVE" -> APPROVE;
            case "OVERRIDE", "CORRECT" -> OVERRIDE;
            case "NEW_STANDARD", "REGISTER_NEW" -> NEW_STANDARD;
            case "EXCLUDE" -> EXCLUDE;
            case "WITHDRAW", "REVERT" -> WITHDRAW;
            default -> throw ReviewException.badRequest(
                    "INVALID_REVIEW_ACTION",
                    "지원하지 않는 HR 검토 action입니다: " + raw
            );
        };
    }

    public boolean confirmsStandard() {
        return this == APPROVE || this == OVERRIDE || this == NEW_STANDARD;
    }
}
