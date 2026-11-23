package com.jevra.server.dto;

import jakarta.validation.Valid;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.time.YearMonth;
import java.util.List;

public record GraphSearchRequest(
        @NotBlank @Pattern(regexp = "query") String type,
        @Size(max = 100) String conversationId,
        @NotBlank @Pattern(regexp = "employee_search|employee_detail|project_detail|project_recommendation")
        String intent,
        @Size(max = 50) String searchType,
        @Valid Filters filters,
        @Valid Target target,
        @Valid @Size(max = 50) List<ResolvedTerm> resolved,
        @Min(1) @Max(50) Integer limit
) {
    private static final String STANDARD_ID = "[A-Z]{1,3}[0-9]{1,4}";

    public record Filters(
            @Size(max = 20) List<@NotBlank @Pattern(regexp = STANDARD_ID) String> skillIds,
            @Size(max = 20) List<@NotBlank @Pattern(regexp = STANDARD_ID) String> memberSkillIds,
            @Pattern(regexp = "all|any") String skillMatch,
            @Size(max = 20) List<@NotBlank @Pattern(regexp = STANDARD_ID) String> roleIds,
            @Size(max = 20) List<@NotBlank @Pattern(regexp = STANDARD_ID) String> domainIds,
            @Size(max = 20) List<@NotBlank @Pattern(regexp = STANDARD_ID) String> clientIds,
            @Size(max = 20) List<@NotBlank @Pattern(regexp = STANDARD_ID) String> projectIds,
            @Size(max = 20) List<@NotBlank @Pattern(regexp = STANDARD_ID) String> certificationIds,
            @Size(max = 20) List<@NotBlank @Pattern(regexp = STANDARD_ID) String> jobIds,
            @Size(max = 20) List<@NotBlank @Pattern(regexp = STANDARD_ID) String> skillsetIds,
            @Size(max = 20) List<@NotBlank @Pattern(regexp = STANDARD_ID) String> jobGradeIds,
            @Size(max = 20) List<@NotBlank @Pattern(regexp = STANDARD_ID) String> teamIds,
            @Min(0) Integer minCareerYears,
            @Pattern(regexp = "total|job") String careerScope,
            @Valid Period period
    ) {
        public static final Filters EMPTY = new Filters(
                null, null, null, null, null, null, null, null, null, null, null, null, null, null, null);

        public record Period(YearMonth from, YearMonth to) {}
    }

    public record Target(
            @Pattern(regexp = "V[0-9]{3,}") String employeeId,
            @Pattern(regexp = "P[0-9]{4}") String projectId
    ) {
        public static final Target EMPTY = new Target(null, null);
    }

    public record ResolvedTerm(
            @NotBlank String text,
            @NotBlank String field,
            @NotBlank @Pattern(regexp = STANDARD_ID) String standardId,
            @NotBlank String standardName,
            @DecimalMin("0.0") @DecimalMax("1.0") Double confidence
    ) {}

    public int resultLimit() {
        return limit == null ? 20 : limit;
    }
}

