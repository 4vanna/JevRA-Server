package com.jevra.server.standard;

import com.jevra.server.standard.dto.ProjectOfficialRelationsResponse;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/**
 * 프로젝트 공식 관계 통합 조회(API-015) 및 HR 승인 근거 철회(API-016) API (#108, JEV-168).
 */
@RestController
@RequestMapping("/api/v1/projects")
public class ProjectOfficialRelationController {

    private final ProjectOfficialRelationService officialRelationService;

    public ProjectOfficialRelationController(ProjectOfficialRelationService officialRelationService) {
        this.officialRelationService = officialRelationService;
    }

    /** API-015: 프로젝트별 공식 고객사·도메인·기술 통합 조회 (인증 사용자 전체). */
    @GetMapping("/{projectId}/official-relations")
    public ProjectOfficialRelationsResponse getOfficialRelations(@PathVariable String projectId) {
        return officialRelationService.getOfficialRelations(projectId);
    }

    /** API-016: HR 승인 공식 관계 근거 1건 철회 (HR 전용, SEED 철회 403 차단). */
    @DeleteMapping("/{projectId}/official-relations/{relationType}/{relationId}")
    @PreAuthorize("hasRole('HR')")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void revokeOfficialRelation(
            @PathVariable String projectId,
            @PathVariable String relationType,
            @PathVariable String relationId
    ) {
        officialRelationService.revokeOfficialRelation(projectId, relationType, relationId);
    }
}
