package com.jevra.server.standard;

import com.jevra.server.standard.dto.AliasListResponse;
import com.jevra.server.standard.dto.CreateAliasRequest;
import com.jevra.server.standard.dto.CreateAliasResponse;
import com.jevra.server.standard.dto.CreateStandardEntityRequest;
import com.jevra.server.standard.dto.CreateStandardEntityResponse;
import com.jevra.server.standard.dto.StandardEntityDetailResponse;
import com.jevra.server.standard.dto.StandardEntityListResponse;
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
@RestController
@RequestMapping("/api/v1")
public class StandardEntityController {

    private final StandardEntityService service;

    public StandardEntityController(StandardEntityService service) {
        this.service = service;
    }

    /** API-009: 11종 표준 엔티티 검색 (인증된 전체 역할 허용). */
    @GetMapping("/standard-entities")
    public StandardEntityListResponse search(
            @RequestParam String type,
            @RequestParam(required = false) String q,
            @RequestParam(required = false) Integer page,
            @RequestParam(required = false) Integer size
    ) {
        return service.search(type, q, page, size);
    }

    /** API-010: 표준 엔티티 단건 상세 조회 (인증된 전체 역할 허용). */
    @GetMapping("/standard-entities/{type}/{standardId}")
    public StandardEntityDetailResponse getDetail(
            @PathVariable String type,
            @PathVariable String standardId
    ) {
        return service.getDetail(type, standardId);
    }

    /** API-011: 신규 표준 엔티티 등록 (HR 전용). */
    @PostMapping("/standard-entities")
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasRole('HR')")
    public CreateStandardEntityResponse createStandardEntity(@Valid @RequestBody CreateStandardEntityRequest request) {
        return service.createStandardEntity(request);
    }

    /** API-012: 표준 엔티티별 별칭 목록 조회 (HR 전용). {@code activeOnly=false}면 비활성 별칭도 포함. */
    @GetMapping("/standard-entities/{type}/{standardId}/aliases")
    @PreAuthorize("hasRole('HR')")
    public AliasListResponse listAliases(
            @PathVariable String type,
            @PathVariable String standardId,
            @RequestParam(defaultValue = "true") boolean activeOnly
    ) {
        return service.listAliases(type, standardId, activeOnly);
    }

    /** API-013: 표준 엔티티 별칭 추가 (HR 전용). */
    @PostMapping("/standard-entities/{type}/{standardId}/aliases")
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasRole('HR')")
    public CreateAliasResponse createAlias(
            @PathVariable String type,
            @PathVariable String standardId,
            @Valid @RequestBody CreateAliasRequest request
    ) {
        return service.createAlias(type, standardId, request);
    }

    /** API-014: 별칭 비활성화 (HR 전용, soft delete). */
    @DeleteMapping("/aliases/{aliasId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @PreAuthorize("hasRole('HR')")
    public void deactivateAlias(@PathVariable String aliasId) {
        service.deactivateAlias(aliasId);
    }
}
