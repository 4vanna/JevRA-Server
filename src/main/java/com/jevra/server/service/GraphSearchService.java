package com.jevra.server.service;

import com.jevra.server.dto.GraphData;
import com.jevra.server.dto.GraphSearchRequest;
import com.jevra.server.dto.GraphSearchRequest.Filters;
import com.jevra.server.dto.GraphSearchRequest.Target;
import com.jevra.server.dto.GraphSearchResponse;
import com.jevra.server.repository.GraphSearchRepository;
import com.jevra.server.repository.GraphSearchRepository.Query;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

@Service
public class GraphSearchService {
    private final GraphSearchRepository repository;

    public GraphSearchService(GraphSearchRepository repository) {
        this.repository = repository;
    }

    public GraphSearchResponse search(GraphSearchRequest request) {
        Filters filters = request.filters() == null ? Filters.EMPTY : request.filters();
        Target target = request.target() == null ? Target.EMPTY : request.target();
        List<Map<String, Object>> results = switch (request.intent()) {
            case "employee_search" -> repository.execute(
                    Query.EMPLOYEE_SEARCH, employeeSearchParameters(request, filters));
            case "employee_detail" -> repository.execute(
                    Query.EMPLOYEE_DETAIL, Map.of("employeeId", requiredId(target.employeeId(), "target.employeeId")));
            case "project_detail" -> repository.execute(
                    Query.PROJECT_DETAIL, Map.of("projectId", requiredId(target.projectId(), "target.projectId")));
            case "project_recommendation" -> repository.execute(
                    Query.PROJECT_RECOMMENDATION, Map.of(
                            "projectId", requiredId(target.projectId(), "target.projectId"),
                            "limit", request.resultLimit()));
            default -> throw badRequest("Unsupported intent");
        };

        return new GraphSearchResponse(results, expandGraph(results, request, target));
    }

    private Map<String, Object> employeeSearchParameters(GraphSearchRequest request, Filters filters) {
        Map<String, Object> parameters = new LinkedHashMap<>();
        parameters.put("skillIds", ids(filters.skillIds()));
        parameters.put("memberSkillIds", ids(filters.memberSkillIds()));
        parameters.put("skillMatch", filters.skillMatch() == null ? "all" : filters.skillMatch());
        parameters.put("roleIds", ids(filters.roleIds()));
        parameters.put("domainIds", ids(filters.domainIds()));
        parameters.put("clientIds", ids(filters.clientIds()));
        parameters.put("projectIds", ids(filters.projectIds()));
        parameters.put("certificationIds", ids(filters.certificationIds()));
        parameters.put("jobIds", ids(filters.jobIds()));
        parameters.put("skillsetIds", ids(filters.skillsetIds()));
        parameters.put("jobGradeIds", ids(filters.jobGradeIds()));
        parameters.put("teamIds", ids(filters.teamIds()));
        parameters.put("minCareerYears", filters.minCareerYears());
        parameters.put("careerScope", filters.careerScope() == null ? "total" : filters.careerScope());
        parameters.put("periodFrom", filters.period() == null || filters.period().from() == null
                ? null : filters.period().from().toString());
        parameters.put("periodTo", filters.period() == null || filters.period().to() == null
                ? null : filters.period().to().toString());
        parameters.put("limit", request.resultLimit());

        if (filters.period() != null && filters.period().from() != null && filters.period().to() != null
                && filters.period().from().isAfter(filters.period().to())) {
            throw badRequest("filters.period.from cannot be after filters.period.to");
        }
        boolean hasListCondition = parameters.values().stream()
                .filter(List.class::isInstance)
                .map(List.class::cast)
                .anyMatch(list -> !list.isEmpty());
        if (!hasListCondition && filters.minCareerYears() == null && filters.period() == null) {
            throw badRequest("employee_search requires at least one search condition");
        }
        return parameters;
    }

    private GraphData expandGraph(List<Map<String, Object>> results, GraphSearchRequest request, Target target) {
        if (results.isEmpty()) {
            return GraphData.EMPTY;
        }
        var employeeIds = new LinkedHashSet<String>();
        var projectIds = new LinkedHashSet<String>();
        if ("project_recommendation".equals(request.intent()) && target.projectId() != null) {
            projectIds.add(target.projectId());
        }
        // 결과 순서대로 최대 10개까지만 그래프에 보여준다. 결과 목록은 줄이지 않는다.
        for (var row : results) {
            if (employeeIds.size() + projectIds.size() < GraphData.MAX_NODES
                    && row.get("employeeId") instanceof String id) {
                employeeIds.add(id);
            }
            if (employeeIds.size() + projectIds.size() < GraphData.MAX_NODES
                    && row.get("projectId") instanceof String id) {
                projectIds.add(id);
            }
        }
        if (employeeIds.isEmpty() && projectIds.isEmpty()) {
            return GraphData.EMPTY;
        }

        var rows = repository.execute(Query.GRAPH_EXPAND, Map.of(
                "employeeIds", List.copyOf(employeeIds),
                "projectIds", List.copyOf(projectIds),
                "graphLimit", GraphData.MAX_NODES));
        var nodes = new LinkedHashMap<String, GraphData.Node>();
        var edges = new LinkedHashSet<GraphData.Edge>();
        // 검색 결과를 먼저 모두 넣고, 남은 자리에 연결된 노드를 넣는다.
        for (var row : rows) {
            addNode(nodes, row.get("root"));
        }
        for (var row : rows) {
            String rootId = addNode(nodes, row.get("root"));
            String neighborId = addNode(nodes, row.get("neighbor"));
            if (rootId != null && neighborId != null && row.get("relationshipType") instanceof String type) {
                boolean outgoing = Boolean.TRUE.equals(row.get("outgoing"));
                String source = outgoing ? rootId : neighborId;
                String targetId = outgoing ? neighborId : rootId;
                edges.add(new GraphData.Edge(source, targetId, type));
            }
        }
        return new GraphData(List.copyOf(nodes.values()), List.copyOf(edges));
    }

    private String addNode(Map<String, GraphData.Node> nodes, Object value) {
        if (!(value instanceof Map<?, ?> node)) {
            return null;
        }
        String id = (String) node.get("id");
        String type = (String) node.get("type");
        String label = (String) node.get("label");
        if (id == null || type == null) {
            return null;
        }
        if (!nodes.containsKey(id)) {
            if (nodes.size() >= GraphData.MAX_NODES) {
                return null;
            }
            nodes.put(id, new GraphData.Node(id, type, label));
        }
        return id;
    }

    private static List<String> ids(List<String> values) {
        if (values == null) {
            return List.of();
        }
        return values.stream().map(String::strip).distinct().toList();
    }

    private static String requiredId(String value, String field) {
        if (value == null || value.isBlank()) {
            throw badRequest(field + " is required");
        }
        return value.strip();
    }

    private static ResponseStatusException badRequest(String message) {
        return new ResponseStatusException(HttpStatus.BAD_REQUEST, message);
    }
}

