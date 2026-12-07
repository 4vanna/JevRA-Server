package com.jevra.server.standard;

import com.jevra.server.standard.dto.ProjectOfficialRelationsResponse;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.tags.Tag;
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
@Tag(name = "13. 프로젝트 공식 관계", description = "프로젝트별 공식 고객사·도메인·기술 통합 조회 및 HR 승인 근거 철회")
@RestController
@RequestMapping("/api/v1/projects")
public class ProjectOfficialRelationController {

    private final ProjectOfficialRelationService officialRelationService;

    public ProjectOfficialRelationController(ProjectOfficialRelationService officialRelationService) {
        this.officialRelationService = officialRelationService;
    }

    /** API-015: 프로젝트별 공식 고객사·도메인·기술 통합 조회 (인증 사용자 전체). */
    @Operation(
            summary = "프로젝트 공식 관계 통합 조회 (API-015)",
            description = "[인증 전체] 특정 프로젝트에 연결된 공식 고객사·도메인·기술 스택과 출처 근거를 통합 조회합니다."
    )
    @GetMapping("/{projectId}/official-relations")
    public ProjectOfficialRelationsResponse getOfficialRelations(
            @Parameter(description = "프로젝트 표준 ID") @PathVariable String projectId
    ) {
        return officialRelationService.getOfficialRelations(projectId);
    }

    /** API-016: HR 승인 공식 관계 근거 1건 철회 (HR 전용, SEED 철회 403 차단). */
    @Operation(
            summary = "HR 승인 공식 프로젝트 관계 철회 (API-016)",
            description = "[HR 전용] HR 승인으로 추가된 공식 프로젝트 관계 근거 1건을 철회합니다. 초기 SEED 관계는 403으로 차단됩니다."
    )
    @DeleteMapping("/{projectId}/official-relations/{relationType}/{relationId}")
    @PreAuthorize("hasRole('HR')")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void revokeOfficialRelation(
            @Parameter(description = "프로젝트 표준 ID") @PathVariable String projectId,
            @Parameter(description = "관계 유형 (CLIENT, DOMAIN, SKILL 등)") @PathVariable String relationType,
            @Parameter(description = "철회할 관계 ID") @PathVariable String relationId
    ) {
        officialRelationService.revokeOfficialRelation(projectId, relationType, relationId);
    }
}
