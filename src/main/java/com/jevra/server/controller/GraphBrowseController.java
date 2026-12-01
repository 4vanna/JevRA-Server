package com.jevra.server.controller;

import com.jevra.server.dto.GraphData;
import com.jevra.server.dto.GraphNodeDetailResponse;
import com.jevra.server.dto.GraphRelationshipType;
import com.jevra.server.service.GraphBrowseService;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import java.util.List;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/graph")
public class GraphBrowseController {
    private final GraphBrowseService service;

    public GraphBrowseController(GraphBrowseService service) {
        this.service = service;
    }

    @GetMapping
    public GraphData browse(
            @RequestParam(required = false) String nodeId,
            @RequestParam(defaultValue = "" + GraphData.MAX_NODES) @Min(1) @Max(GraphData.MAX_NODES) int limit) {
        return service.browse(nodeId, limit);
    }

    @GetMapping("/nodes/{nodeId}")
    public GraphNodeDetailResponse detail(
            @PathVariable @NotBlank String nodeId,
            @RequestParam(defaultValue = "") List<GraphRelationshipType> types,
            @RequestParam(defaultValue = "0") @Min(0) @Max(10_000) int offset,
            @RequestParam(defaultValue = "" + GraphData.MAX_NODES) @Min(1) @Max(GraphData.MAX_NODES) int limit) {
        return service.detail(nodeId, types, offset, limit);
    }
}
