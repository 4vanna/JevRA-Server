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
    @GetMapping
    public GraphResponse browse(
            @RequestParam(required = false) String centerNodeId,
            @RequestParam(defaultValue = "1") @Min(1) @Max(2) int depth,
            @RequestParam(defaultValue = "" + GraphData.MAX_NODES) @Min(1) @Max(GraphData.MAX_NODES) int limitNodes,
            @RequestParam(defaultValue = "100") @Min(1) @Max(200) int limitEdges,
            @RequestParam(defaultValue = "") List<GraphNodeType> nodeTypes,
            @AuthenticationPrincipal Jwt jwt) {
        return service.browse(scope(jwt), centerNodeId, depth, limitNodes, limitEdges, nodeTypes);
    }

    /**
     * 인재 분석 첫 화면의 점 구름. 노드 수 제한 없이 전체 노드 요약을 반환한다.
     *
     * @param includeIsolated true면 관계가 하나도 없는 노드도 담는다
     */
    @GetMapping("/overview")
    public GraphOverviewResponse overview(
            @RequestParam(defaultValue = "") List<GraphNodeType> nodeTypes,
            @RequestParam(defaultValue = "false") boolean includeIsolated,
            @AuthenticationPrincipal Jwt jwt) {
        return service.overview(scope(jwt), nodeTypes, includeIsolated);
    }

    @GetMapping("/nodes/{nodeId}")
    public GraphNodeDetailResponse detail(@PathVariable @NotBlank String nodeId, @AuthenticationPrincipal Jwt jwt) {
        return service.detail(scope(jwt), nodeId);
    }

    /** @param types 펼칠 관계 종류. 비어 있으면 전부 */
    @GetMapping("/nodes/{nodeId}/neighbors")
    public GraphNeighborsResponse neighbors(
            @PathVariable @NotBlank String nodeId,
            @RequestParam(required = false) String cursor,
            @RequestParam(defaultValue = "" + GraphData.MAX_NODES) @Min(1) @Max(GraphData.MAX_NODES) int limit,
            @RequestParam(defaultValue = "") List<GraphRelationshipType> types,
            @AuthenticationPrincipal Jwt jwt) {
        return service.neighbors(scope(jwt), nodeId, cursor, limit, types);
    }

    private Scope scope(Jwt jwt) {
        return accessScope.resolve(Viewer.from(jwt));
    }
}
