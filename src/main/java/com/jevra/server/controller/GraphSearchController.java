package com.jevra.server.controller;

import com.jevra.server.dto.GraphSearchRequest;
import com.jevra.server.dto.GraphSearchResponse;
import com.jevra.server.service.GraphSearchService;
import com.jevra.server.service.Viewer;
import jakarta.validation.Valid;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

/**
 * 그래프 검색. 다른 API와 같이 {@code /api/v1} 아래로 옮겼고 (#121, JEV-175),
 * 이전 주소 {@code /api/graph/search}는 호환을 위해 당분간 함께 받는다.
 */
@RestController
public class GraphSearchController {
    private final GraphSearchService service;

    public GraphSearchController(GraphSearchService service) {
        this.service = service;
    }

    @PostMapping({"/api/v1/graph/search", "/api/graph/search"})
    public GraphSearchResponse search(@Valid @RequestBody GraphSearchRequest request,
                                      @AuthenticationPrincipal Jwt jwt) {
        return service.search(request, Viewer.from(jwt));
    }
}

