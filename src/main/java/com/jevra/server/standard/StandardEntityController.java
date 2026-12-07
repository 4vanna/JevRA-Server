package com.jevra.server.standard;

import com.jevra.server.standard.dto.AliasListResponse;
import com.jevra.server.standard.dto.CreateAliasRequest;
import com.jevra.server.standard.dto.CreateAliasResponse;
import com.jevra.server.standard.dto.CreateStandardEntityRequest;
import com.jevra.server.standard.dto.CreateStandardEntityResponse;
import com.jevra.server.standard.dto.StandardEntityDetailResponse;
import com.jevra.server.standard.dto.StandardEntityListResponse;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/**
 * 표준 엔티티 마스터(11종) 및 별칭 관리 REST API (API-009~014).
 */
@Tag(name = "12. 표준 엔티티 및 별칭", description = "11종 표준 엔티티 마스터 검색·상세·신규 등록 및 별칭 관리")
@RestController
@RequestMapping("/api/v1")
public class StandardEntityController {

    private final StandardEntityService service;

    public StandardEntityController(StandardEntityService service) {
        this.service = service;
    }

    /** API-009: 11종 표준 엔티티 검색 (인증된 전체 역할 허용). */
    @Operation(
            summary = "표준 엔티티 검색 (API-009)",
            description = "[인증 전체] 11종 표준 엔티티(SKILL, TEAM, PROJECT 등)를 유형과 검색어로 조회합니다."
    )
    @GetMapping("/standard-entities")
    public StandardEntityListResponse search(
            @Parameter(description = "표준 엔티티 유형 (예: SKILL, TEAM, PROJECT, CLIENT, DOMAIN 등)") @RequestParam String type,
            @Parameter(description = "표준명·별칭 검색어") @RequestParam(required = false) String q,
            @RequestParam(required = false) Integer page,
            @RequestParam(required = false) Integer size
    ) {
        return service.search(type, q, page, size);
    }

    /** API-010: 표준 엔티티 단건 상세 조회 (인증된 전체 역할 허용). */
    @Operation(
            summary = "표준 엔티티 단건 상세 조회 (API-010)",
            description = "[인증 전체] 특정 유형·ID의 표준 엔티티 상세 정보를 조회합니다."
    )
    @GetMapping("/standard-entities/{type}/{standardId}")
    public StandardEntityDetailResponse getDetail(
            @Parameter(description = "표준 엔티티 유형") @PathVariable String type,
            @Parameter(description = "표준 엔티티 ID") @PathVariable String standardId
    ) {
        return service.getDetail(type, standardId);
    }

    /** API-011: 신규 표준 엔티티 등록 (HR 전용). */
    @Operation(
            summary = "신규 표준 엔티티 등록 (API-011)",
            description = "[HR 전용] 새로운 표준 엔티티를 마스터에 등록합니다."
    )
    @PostMapping("/standard-entities")
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasRole('HR')")
    public CreateStandardEntityResponse createStandardEntity(@Valid @RequestBody CreateStandardEntityRequest request) {
        return service.createStandardEntity(request);
    }

    /** API-012: 표준 엔티티별 별칭 목록 조회 (HR 전용). {@code activeOnly=false}면 비활성 별칭도 포함. */
    @Operation(
            summary = "표준 엔티티 별칭 목록 조회 (API-012)",
            description = "[HR 전용] 특정 표준 엔티티에 등록된 별칭 목록을 조회합니다. activeOnly=false면 비활성 별칭도 포함합니다."
    )
    @GetMapping("/standard-entities/{type}/{standardId}/aliases")
    @PreAuthorize("hasRole('HR')")
    public AliasListResponse listAliases(
            @Parameter(description = "표준 엔티티 유형") @PathVariable String type,
            @Parameter(description = "표준 엔티티 ID") @PathVariable String standardId,
            @Parameter(description = "true면 활성 별칭만 조회") @RequestParam(defaultValue = "true") boolean activeOnly
    ) {
        return service.listAliases(type, standardId, activeOnly);
    }

    /** API-013: 표준 엔티티 별칭 추가 (HR 전용). */
    @Operation(
            summary = "표준 엔티티 별칭 추가 (API-013)",
            description = "[HR 전용] 특정 표준 엔티티에 새 별칭(동의어·약어 등)을 등록합니다."
    )
    @PostMapping("/standard-entities/{type}/{standardId}/aliases")
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasRole('HR')")
    public CreateAliasResponse createAlias(
            @Parameter(description = "표준 엔티티 유형") @PathVariable String type,
            @Parameter(description = "표준 엔티티 ID") @PathVariable String standardId,
            @Valid @RequestBody CreateAliasRequest request
    ) {
        return service.createAlias(type, standardId, request);
    }

    /** API-014: 별칭 비활성화 (HR 전용, soft delete). */
    @Operation(
            summary = "표준 엔티티 별칭 비활성화 (API-014)",
            description = "[HR 전용] 등록된 별칭을 비활성(소프트 삭제) 처리합니다."
    )
    @DeleteMapping("/aliases/{aliasId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @PreAuthorize("hasRole('HR')")
    public void deactivateAlias(@Parameter(description = "비활성화할 별칭 ID") @PathVariable String aliasId) {
        service.deactivateAlias(aliasId);
    }
}
