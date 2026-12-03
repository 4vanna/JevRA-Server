package com.jevra.server.standard.dto;

import java.util.List;

/** API-015: 프로젝트별 공식 관계 통합 조회 응답 DTO (#108, JEV-168). */
public record ProjectOfficialRelationsResponse(
        String projectId,
        String projectName,
        List<ClientRelation> clients,
        List<DomainRelation> domains,
        List<SkillRelation> skills
) {

    public record ClientRelation(
            String clientId,
            String name,
            String relationshipKind,
            List<String> sources,
            List<EvidenceRow> evidenceRows
    ) {
    }

    public record DomainRelation(
            String domainId,
            String name,
            List<String> sources,
            List<EvidenceRow> evidenceRows
    ) {
    }

    public record SkillRelation(
            String skillId,
            String name,
            List<String> sources,
            List<EvidenceRow> evidenceRows
    ) {
    }

    public record EvidenceRow(
            long relationId,
            String source,
            String decisionId,
            String sourceFileId
    ) {
    }
}
