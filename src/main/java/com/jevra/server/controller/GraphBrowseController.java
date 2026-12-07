package com.jevra.server.controller;

import com.jevra.server.dto.GraphData;
import com.jevra.server.dto.GraphNeighborsResponse;
import com.jevra.server.dto.GraphNodeDetailResponse;
import com.jevra.server.dto.GraphNodeType;
import com.jevra.server.dto.GraphOverviewResponse;
import com.jevra.server.dto.GraphRelationshipType;
import com.jevra.server.dto.GraphResponse;
import com.jevra.server.profile.ProfileAccessScope;
import com.jevra.server.profile.ProfileAccessScope.Scope;
import com.jevra.server.service.GraphBrowseService;
import com.jevra.server.service.Viewer;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import java.util.List;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** 그래프 조회. 역할별 조회 범위 밖 직원은 나오지 않는다 (HR·PM 전사, 팀장 담당 팀원과 본인, 직원 본인). */
@Tag(name = "04. 지식그래프 탐색", description = "인재 분석 지식그래프 전체 점 구름·중심 노드 탐색·노드 상세·이웃 확장 조회")
@RestController
@RequestMapping("/api/v1/graph")
public class GraphBrowseController {
    private final GraphBrowseService service;
    private final ProfileAccessScope accessScope;

    public GraphBrowseController(GraphBrowseService service, ProfileAccessScope accessScope) {
        this.service = service;
        this.accessScope = accessScope;
    }

    /** @param centerNodeId 중심 노드 (예: EMPLOYEE:V069). 없으면 전체에서 고른다. */
    @Operation(
            summary = "중심 노드 기준 그래프 탐색",
            description = "[역할별 조회 범위] 지정한 중심 노드에서 depth(1~2) 범위의 노드와 엣지를 조회합니다. centerNodeId 미지정 시 전체 범위에서 선택합니다."
    )
    @GetMapping
    public GraphResponse browse(
            @Parameter(description = "중심 노드 ID (예: EMPLOYEE:V069). 생략 시 전체에서 자동 선택") @RequestParam(required = false) String centerNodeId,
            @Parameter(description = "탐색 깊이 (1~2)") @RequestParam(defaultValue = "1") @Min(1) @Max(2) int depth,
            @Parameter(description = "최대 반환 노드 수") @RequestParam(defaultValue = "" + GraphData.MAX_NODES) @Min(1) @Max(GraphData.MAX_NODES) int limitNodes,
            @Parameter(description = "최대 반환 엣지 수") @RequestParam(defaultValue = "100") @Min(1) @Max(200) int limitEdges,
            @Parameter(description = "포함할 노드 유형 필터") @RequestParam(defaultValue = "") List<GraphNodeType> nodeTypes,
            @AuthenticationPrincipal Jwt jwt) {
        return service.browse(scope(jwt), centerNodeId, depth, limitNodes, limitEdges, nodeTypes);
    }

    /**
     * 인재 분석 첫 화면의 점 구름. 노드 수 제한 없이 전체 노드 요약을 반환한다.
     *
     * @param includeIsolated true면 관계가 하나도 없는 노드도 담는다
     */
    @Operation(
            summary = "전체 그래프 노드 요약 조회 (점 구름)",
            description = "[역할별 조회 범위] 인재 분석 첫 화면용 전체 노드 요약을 수량 제한 없이 반환합니다."
    )
    @GetMapping("/overview")
    public GraphOverviewResponse overview(
            @Parameter(description = "포함할 노드 유형 필터") @RequestParam(defaultValue = "") List<GraphNodeType> nodeTypes,
            @Parameter(description = "true면 연결된 관계가 없는 고립 노드도 포함") @RequestParam(defaultValue = "false") boolean includeIsolated,
            @AuthenticationPrincipal Jwt jwt) {
        return service.overview(scope(jwt), nodeTypes, includeIsolated);
    }

    @Operation(
            summary = "그래프 노드 상세 조회",
            description = "[역할별 조회 범위] 특정 노드 ID의 상세 속성과 메타정보를 조회합니다."
    )
    @GetMapping("/nodes/{nodeId}")
    public GraphNodeDetailResponse detail(
            @Parameter(description = "노드 ID (예: EMPLOYEE:V069)") @PathVariable @NotBlank String nodeId,
            @AuthenticationPrincipal Jwt jwt) {
        return service.detail(scope(jwt), nodeId);
    }

    /** @param types 펼칠 관계 종류. 비어 있으면 전부 */
    @Operation(
            summary = "그래프 노드 이웃 확장 조회",
            description = "[역할별 조회 범위] 특정 노드에 연결된 이웃 노드와 관계를 커서 기반으로 페이지네이션 조회합니다."
    )
    @GetMapping("/nodes/{nodeId}/neighbors")
    public GraphNeighborsResponse neighbors(
            @Parameter(description = "기준 노드 ID (예: EMPLOYEE:V069)") @PathVariable @NotBlank String nodeId,
            @Parameter(description = "다음 페이지 조회용 커서") @RequestParam(required = false) String cursor,
            @Parameter(description = "한 번에 펼칠 최대 이웃 수") @RequestParam(defaultValue = "" + GraphData.MAX_NODES) @Min(1) @Max(GraphData.MAX_NODES) int limit,
            @Parameter(description = "펼칠 관계 유형 필터. 비어 있으면 전체 관계 포함") @RequestParam(defaultValue = "") List<GraphRelationshipType> types,
            @AuthenticationPrincipal Jwt jwt) {
        return service.neighbors(scope(jwt), nodeId, cursor, limit, types);
    }

    private Scope scope(Jwt jwt) {
        return accessScope.resolve(Viewer.from(jwt));
    }
}
