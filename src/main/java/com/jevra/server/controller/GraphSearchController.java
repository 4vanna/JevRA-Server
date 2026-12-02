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
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/graph")
public class GraphSearchController {
    private final GraphSearchService service;

    public GraphSearchController(GraphSearchService service) {
        this.service = service;
    }

    @PostMapping("/search")
    public GraphSearchResponse search(@Valid @RequestBody GraphSearchRequest request,
                                      @AuthenticationPrincipal Jwt jwt) {
        return service.search(request, Viewer.from(jwt));
    }
}

