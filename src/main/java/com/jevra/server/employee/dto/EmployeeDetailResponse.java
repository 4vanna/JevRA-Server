package com.jevra.server.employee.dto;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

/** API-035: 직원 통합 프로필 상세 모달 응답 DTO (#109, JEV-169). */
public record EmployeeDetailResponse(
        String employeeId,
        String name,
        TeamSummary currentTeam,
        CareerSummary career,
        List<JobSkillsetItem> jobSkillsets,
        List<CurrentSkillItem> currentSkills,
        List<ParticipationItem> participations,
        List<CoreCompetencyItem> coreCompetencies,
        List<CertificationItem> certifications,
        List<ExpertActivityItem> expertActivities,
        List<AwardItem> awards,
        List<PendingReviewItem> pendingReviewItems
) {

    public record TeamSummary(String teamId, String name) {
    }

    public record CareerSummary(BigDecimal totalYears, BigDecimal tenureYears) {
    }

    public record JobSkillsetItem(
            String id,
            String jobId,
            String jobName,
            String jobDefinition,
            String jobGradeId,
            String jobGradeName,
            String skillsetId,
            String skillsetName,
            String skillsetScope,
            String sourceKind,
            int level,
            Integer careerMonths,
            LocalDate grantedDate,
            String description,
            String levelReason,
            String sourceRowId,
            String decisionId
    ) {
    }

    public record CurrentSkillItem(
            String memberSkillId,
            String skillName,
            String techCategory,
            String standardSkillId,
            Integer proficiency,
            String decisionId
    ) {
    }

    public record ParticipationItem(
            String participationId,
            String projectId,
            String projectName,
            String businessType,
            List<ParticipationClientItem> clients,
            List<ParticipationDomainItem> domains,
            LocalDate startDate,
            LocalDate endDate,
            String startMonth,
            String endMonth,
            boolean isOngoing,
            String relationType,
            String achievement,
            List<ParticipationRoleItem> roles,
            List<ParticipationSkillItem> skills,
            String sourceRowId,
            String decisionId
    ) {
    }

    public record ParticipationClientItem(String clientId, String name) {
    }

    public record ParticipationDomainItem(String domainId, String name) {
    }

    public record ParticipationRoleItem(String roleId, String name, String relationType) {
    }

    public record ParticipationSkillItem(String skillId, String name, String relationType) {
    }

    public record CoreCompetencyItem(String id, String sentence, String sourceRowId) {
    }

    public record CertificationItem(
            String id,
            String certificationId,
            String name,
            String certType,
            String issuer,
            LocalDate acquiredDate,
            String decisionId
    ) {
    }

    public record ExpertActivityItem(
            String id,
            String title,
            String scope,
            String activityType,
            LocalDate startDate,
            LocalDate endDate,
            String description,
            String sourceRowId
    ) {
    }

    public record AwardItem(
            String id,
            String title,
            LocalDate awardDate,
            String awardedBy,
            String reason,
            String sourceRowId
    ) {
    }

    public record PendingReviewItem(
            String decisionId,
            String fileId,
            String sourceRowId,
            int line,
            String section,
            String sourceField,
            String entityType,
            String rawText,
            String hrReason,
            BigDecimal confidence
    ) {
    }
}
