package com.jevra.server.dto;

import jakarta.validation.Valid;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.time.YearMonth;
import java.util.List;

/** 검색 요청. AI 챗봇의 query(JevRA-AI docs/chatbot_query.md)를 그대로 받는다. */
public record GraphSearchRequest(
        @NotBlank @Pattern(regexp = "query") String type,
        @Size(max = 100) String conversationId,
        @NotBlank @Pattern(regexp = "employee_search|similar_experience|project_review|employee_detail"
                + "|available_staff|short_term_support|growth_check|skill_distribution")
        String intent,
        @Valid Filters filters,
        @Valid Target target,
        @Valid @Size(max = 50) List<ResolvedTerm> resolved,
        @Min(1) Integer limit
) {
    private static final String STANDARD_ID = "[A-Z]{1,3}[0-9]{1,4}";
    private static final int MAX_RESULTS = 50;
    private static final int MAX_AGGREGATE_RESULTS = 1000;
    private static final int MAX_IDS = 100;

    public record Filters(
            @Size(max = MAX_IDS) List<@NotBlank @Pattern(regexp = STANDARD_ID) String> skillIds,
            @Size(max = MAX_IDS) List<@NotBlank @Pattern(regexp = STANDARD_ID) String> memberSkillIds,
            @Size(max = MAX_IDS)
            List<@NotNull @Size(max = MAX_IDS) List<@NotBlank @Pattern(regexp = STANDARD_ID) String>> personSkills,
            @Pattern(regexp = "all|any") String skillMatch,
            @Size(max = MAX_IDS) List<@NotBlank @Pattern(regexp = STANDARD_ID) String> roleIds,
            @Size(max = MAX_IDS) List<@NotBlank @Pattern(regexp = STANDARD_ID) String> domainIds,
            @Size(max = MAX_IDS) List<@NotBlank @Pattern(regexp = STANDARD_ID) String> clientIds,
            @Size(max = MAX_IDS) List<@NotBlank @Pattern(regexp = STANDARD_ID) String> projectIds,
            @Size(max = MAX_IDS) List<@NotBlank @Pattern(regexp = STANDARD_ID) String> certificationIds,
            @Size(max = MAX_IDS) List<@NotBlank @Pattern(regexp = STANDARD_ID) String> jobIds,
            @Size(max = MAX_IDS) List<@NotBlank @Pattern(regexp = STANDARD_ID) String> skillsetIds,
            @Size(max = MAX_IDS) List<@NotBlank @Pattern(regexp = STANDARD_ID) String> jobGradeIds,
            @Size(max = MAX_IDS) List<@NotBlank @Pattern(regexp = STANDARD_ID) String> teamIds,
            @Min(0) Integer minCareerYears,
            @Min(1) Integer maxCareerYears,
            @Pattern(regexp = "total|job") String careerScope,
            @Valid Period period,
            @Valid Period availability,
            @Pattern(regexp = "ended|ongoing") String projectStatus
    ) {
        public static final Filters EMPTY = new Filters(null, null, null, null, null, null, null, null, null, null,
                null, null, null, null, null, null, null, null, null);

        public record Period(YearMonth from, YearMonth to) {}
    }

    /**
     * @param similarToProjectId 비슷한 경험을 찾을 기준 프로젝트
     * @param employeeName       질문 속 사람 이름
     */
    public record Target(
            @Pattern(regexp = "V[0-9]{3,}") String employeeId,
            @Pattern(regexp = "P[0-9]{4}") String similarToProjectId,
            @Size(max = 100) String employeeName
    ) {
        public static final Target EMPTY = new Target(null, null, null);
    }

    /** 질문 속 표현을 어떻게 이해했는지. 조회에는 쓰지 않는다. */
    public record ResolvedTerm(
            String text,
            String field,
            List<String> standardIds,
            String status,
            @DecimalMin("0.0") @DecimalMax("1.0") Double confidence,
            List<Suggestion> suggestions,
            String hrReason
    ) {
        public record Suggestion(String standardId, String name, Double probability) {}
    }

    /**
     * 인력 검색 목적은 최대 50개, 전원 집계가 필요한 목적(project_review·skill_distribution)은 최대 1000개까지 돌려준다.
     */
    public int resultLimit() {
        int cap = "project_review".equals(intent) || "skill_distribution".equals(intent)
                ? MAX_AGGREGATE_RESULTS
                : MAX_RESULTS;
        return limit == null ? 20 : Math.min(limit, cap);
    }
}
