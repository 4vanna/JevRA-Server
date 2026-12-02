package com.jevra.server.service;

import com.jevra.server.dto.GraphData;
import com.jevra.server.dto.GraphSearchRequest;
import com.jevra.server.dto.GraphSearchRequest.Filters;
import com.jevra.server.dto.GraphSearchRequest.Filters.Period;
import com.jevra.server.dto.GraphSearchRequest.Target;
import com.jevra.server.dto.GraphSearchResponse;
import com.jevra.server.repository.GraphSearchRepository;
import com.jevra.server.repository.GraphSearchRepository.Query;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.ZoneId;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

@Service
public class GraphSearchService {
    private static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");
    private static final int ALL = Integer.MAX_VALUE;

    private final GraphSearchRepository repository;

    public GraphSearchService(GraphSearchRepository repository) {
        this.repository = repository;
    }

    public GraphSearchResponse search(GraphSearchRequest request) {
        Filters filters = request.filters() == null ? Filters.EMPTY : request.filters();
        Target target = request.target() == null ? Target.EMPTY : request.target();
        rejectInverted(filters.period(), "filters.period");
        rejectInverted(filters.availability(), "filters.availability");
        List<Map<String, Object>> results = switch (request.intent()) {
            case "employee_search" -> withEvidence(searchEmployees(filters, target, request.resultLimit()));
            case "similar_experience" -> withEvidence(searchSimilar(filters, target, request.resultLimit()));
            case "project_review" -> repository.execute(
                    Query.PROJECT_REVIEW, conditions(filters, target, request.resultLimit()));
            case "employee_detail" -> repository.execute(
                    Query.EMPLOYEE_DETAIL, Map.of("employeeId", requiredEmployeeId(target)));
            // 투입 일정, 조직, 직급 데이터가 생기면 연결한다.
            case "available_staff", "short_term_support", "growth_check", "skill_distribution" -> null;
            default -> throw badRequest("Unsupported intent");
        };
        return results == null ? GraphSearchResponse.planned() : GraphSearchResponse.of(results, graph(results));
    }

    private List<Map<String, Object>> searchEmployees(Filters filters, Target target, int limit) {
        return repository.execute(Query.EMPLOYEE_SEARCH, conditions(filters, target, limit));
    }

    private List<Map<String, Object>> searchSimilar(Filters filters, Target target, int limit) {
        if (isBlank(target.similarToProjectId())) {
            return searchEmployees(filters, target, limit);
        }
        var parameters = new HashMap<String, Object>();
        parameters.put("projectId", target.similarToProjectId().strip());
        parameters.put("limit", limit);
        // 다른 조건도 있으면 그 조건에 맞는 사람 안에서 찾는다.
        boolean filtered = !filters.equals(Filters.EMPTY) || !isBlank(target.employeeName());
        parameters.put("employeeIds", filtered ? employeeIds(searchEmployees(filters, target, ALL)) : null);
        return repository.execute(Query.PROJECT_RECOMMENDATION, parameters);
    }

    private static Map<String, Object> conditions(Filters filters, Target target, int limit) {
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
        parameters.put("periodFrom", filters.period() == null ? null : text(filters.period().from()));
        parameters.put("periodTo", filters.period() == null ? null : text(filters.period().to()));
        parameters.put("availableBy", availableBy(filters.availability()));
        parameters.put("endedBefore", filters.projectStatus() == null ? null : LocalDate.now(SEOUL).toString());
        parameters.put("employeeName", isBlank(target.employeeName()) ? null : target.employeeName().strip());
        parameters.put("limit", limit);
        return parameters;
    }

    /** 투입 시점의 마지막 달까지 비어 있으면 투입할 수 있다고 본다. */
    private static String availableBy(Period availability) {
        if (availability == null) {
            return null;
        }
        return text(availability.to() == null ? availability.from() : availability.to());
    }

    /** 직원 결과에 후보 랭킹 근거를 붙인다. 그래프에 없는 값은 null이나 빈 목록이다. */
    private List<Map<String, Object>> withEvidence(List<Map<String, Object>> employees) {
        if (employees.isEmpty()) {
            return employees;
        }
        var evidence = new HashMap<Object, Map<String, Object>>();
        repository.execute(Query.CANDIDATE_EVIDENCE, Map.of("employeeIds", employeeIds(employees)))
                .forEach(row -> evidence.put(row.get("employeeId"), row));
        return employees.stream().<Map<String, Object>>map(employee -> {
            var found = evidence.getOrDefault(employee.get("employeeId"), Map.of());
            var candidate = new LinkedHashMap<>(employee);
            candidate.put("availableFrom", null);
            // 직원은 직무가 여러 개라 목록으로 보낸다 (JevRA-AI#112).
            candidate.put("jobIds", found.getOrDefault("jobIds", List.of()));
            candidate.put("skillsetIds", found.getOrDefault("skillsetIds", List.of()));
            candidate.put("memberSkillIds", found.getOrDefault("memberSkillIds", List.of()));
            candidate.put("projects", found.getOrDefault("projects", List.of()));
            return candidate;
        }).toList();
    }

    /** 결과 순서대로 최대 10개까지만 그래프에 보여준다. 결과 목록은 줄이지 않는다. */
    public GraphData graph(List<Map<String, Object>> results) {
        var ids = new LinkedHashSet<String>();
        for (var row : results) {
            if (row.get("employeeId") instanceof String id) {
                ids.add("EMPLOYEE:" + id);
            } else if (row.get("projectId") instanceof String id) {
                ids.add("PROJECT:" + id);
            }
            if (ids.size() == GraphData.MAX_NODES) {
                break;
            }
        }
        if (ids.isEmpty()) {
            return GraphData.EMPTY;
        }
        var found = new HashMap<String, GraphData.Node>();
        var edges = new LinkedHashSet<GraphData.Edge>();
        for (var row : repository.execute(Query.GRAPH_SEARCH_NODES, Map.of(
                "employeeIds", keys(ids, "EMPLOYEE:"), "projectIds", keys(ids, "PROJECT:")))) {
            GraphData.Node node = GraphData.Node.from(row.get("node"));
            if (node == null) {
                continue;
            }
            found.put(node.id(), node);
            if (row.get("edges") instanceof List<?> values) {
                for (Object value : values) {
                    if (value instanceof Map<?, ?> edge && edge.get("relationshipType") instanceof String type
                            && edge.get("target") instanceof String targetId) {
                        edges.add(GraphData.Edge.of(node.id(), targetId, type, true));
                    }
                }
            }
        }
        return new GraphData(ids.stream().map(found::get).filter(Objects::nonNull).toList(), List.copyOf(edges));
    }

    private static List<String> keys(LinkedHashSet<String> ids, String prefix) {
        return ids.stream().filter(id -> id.startsWith(prefix)).map(id -> id.substring(prefix.length())).toList();
    }

    private static List<String> employeeIds(List<Map<String, Object>> rows) {
        return rows.stream().map(row -> row.get("employeeId")).filter(String.class::isInstance)
                .map(String.class::cast).toList();
    }

    private static List<String> ids(List<String> values) {
        return values == null ? List.of() : values.stream().map(String::strip).distinct().toList();
    }

    private static String text(YearMonth month) {
        return month == null ? null : month.toString();
    }

    private static boolean isBlank(String value) {
        return value == null || value.isBlank();
    }

    private static String requiredEmployeeId(Target target) {
        if (isBlank(target.employeeId())) {
            throw badRequest("target.employeeId is required");
        }
        return target.employeeId().strip();
    }

    private static void rejectInverted(Period period, String field) {
        if (period != null && period.from() != null && period.to() != null && period.from().isAfter(period.to())) {
            throw badRequest(field + ".from cannot be after " + field + ".to");
        }
    }

    private static ResponseStatusException badRequest(String message) {
        return new ResponseStatusException(HttpStatus.BAD_REQUEST, message);
    }
}
