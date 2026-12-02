package com.jevra.server.standard;

import java.util.Locale;
import java.util.regex.Pattern;

/**
 * 정규화 판정 및 표준 마스터 관리 대상 11종 엔티티 유형.
 *
 * <p>BE DB({@code entity_alias.entity_type} 등)에서는 {@link #name()} 값을 사용하며,
 * AI 내보내기(API-049)의 {@code entity_alias} 항목은 AI {@code entity_types.yml} 기준인
 * {@link #aiEntityType()} ({@code CERTIFICATION -> CERT_NAME})으로 직렬화한다.
 */
public enum StandardEntityType {
    CLIENT("client", "C", 2, "^C[0-9]{2,}$", "CLIENT"),
    PROJECT("project", "P", 4, "^P[0-9]{4,}$", "PROJECT"),
    ROLE("role", "R", 2, "^R[0-9]{2,}$", "ROLE"),
    SKILL("skill", "S", 3, "^S[0-9]{3,}$", "SKILL"),
    CERTIFICATION("certification_master", "CE", 3, "^CE[0-9]{3,}$", "CERT_NAME"),
    TEAM("team", "T", 3, "^T[0-9]{3,}$", "TEAM"),
    DOMAIN("domain", "D", 2, "^D[0-9]{2,}$", "DOMAIN"),
    JOB("job", "J", 2, "^J[0-9]{2,}$", "JOB"),
    JOB_GRADE("job_grade", "G", 1, "^G[1-5]$", "JOB_GRADE"),
    SKILLSET("skillset", "SS", 2, "^SS[0-9]{2,}$", "SKILLSET"),
    MEMBER_SKILL("member_skill_catalog", "MS", 3, "^MS[0-9]{3,}$", "MEMBER_SKILL");

    private final String tableName;
    private final String idPrefix;
    private final int idDigits;
    private final Pattern idPattern;
    private final String aiEntityType;

    StandardEntityType(String tableName, String idPrefix, int idDigits, String idRegex, String aiEntityType) {
        this.tableName = tableName;
        this.idPrefix = idPrefix;
        this.idDigits = idDigits;
        this.idPattern = Pattern.compile(idRegex);
        this.aiEntityType = aiEntityType;
    }

    public String tableName() {
        return tableName;
    }

    public String idPrefix() {
        return idPrefix;
    }

    public int idDigits() {
        return idDigits;
    }

    public String aiEntityType() {
        return aiEntityType;
    }

    public boolean matchesIdFormat(String standardId) {
        return standardId != null && idPattern.matcher(standardId).matches();
    }

    public String formatId(int sequenceNumber) {
        return idPrefix + String.format(Locale.ROOT, "%0" + idDigits + "d", sequenceNumber);
    }

    public static StandardEntityType parse(String rawType) {
        if (rawType == null || rawType.isBlank()) {
            throw StandardEntityException.badRequest("INVALID_ENTITY_TYPE", "표준 엔티티 유형(type)이 필요합니다.");
        }
        String normalized = rawType.trim().toUpperCase(Locale.ROOT);
        for (StandardEntityType value : values()) {
            if (value.name().equals(normalized)) {
                return value;
            }
        }
        throw StandardEntityException.badRequest("INVALID_ENTITY_TYPE", "지원하지 않는 표준 엔티티 유형입니다: " + rawType);
    }
}
