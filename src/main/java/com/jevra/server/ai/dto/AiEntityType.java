package com.jevra.server.ai.dto;

/**
 * AI 정규화 대상 엔티티 유형 (JevRA-AI 실제 출력 11종 기준).
 *
 * <p>Jev는 자격증을 {@code CERT_NAME}으로 출력하며, BE DB({@code entity_type}) 저장 시
 * {@link #dbEntityType()}으로 {@code CERTIFICATION}과 매핑한다.
 * 또한 AI 전달 가이드에 따라 행마다 답이 달라지는 {@code TEAM}, {@code PROJECT}, {@code CLIENT}는
 * 묶음 검토({@code review_cluster}) 대상에서 제외하고 개별 검토한다.
 */
public enum AiEntityType {
    PROJECT("PROJECT", false),
    CLIENT("CLIENT", false),
    ROLE("ROLE", true),
    SKILL("SKILL", true),
    DOMAIN("DOMAIN", true),
    TEAM("TEAM", false),
    JOB("JOB", true),
    JOB_GRADE("JOB_GRADE", true),
    SKILLSET("SKILLSET", true),
    MEMBER_SKILL("MEMBER_SKILL", true),
    CERT_NAME("CERTIFICATION", true);

    private final String dbEntityType;
    private final boolean clusterable;

    AiEntityType(String dbEntityType, boolean clusterable) {
        this.dbEntityType = dbEntityType;
        this.clusterable = clusterable;
    }

    /**
     * BE RDB({@code decision_log.entity_type}, {@code review_cluster.entity_type},
     * {@code entity_alias.entity_type})에 저장하는 표준 엔티티 유형명.
     */
    public String dbEntityType() {
        return dbEntityType;
    }

    /**
     * HR 검토 시 동일 표기 묶음({@code review_cluster}) 대상 여부.
     * {@code TEAM}, {@code PROJECT}, {@code CLIENT}는 행마다 답이 달라 묶지 않는다.
     */
    public boolean isClusterable() {
        return clusterable;
    }
}
