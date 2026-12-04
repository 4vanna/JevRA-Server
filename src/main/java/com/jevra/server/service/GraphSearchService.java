package com.jevra.server.service;

import com.jevra.server.dto.GraphData;
import com.jevra.server.dto.GraphSearchRequest;
import com.jevra.server.dto.GraphSearchRequest.Filters;
import com.jevra.server.dto.GraphSearchRequest.Filters.Period;
import com.jevra.server.dto.GraphSearchRequest.Target;
import com.jevra.server.dto.GraphSearchResponse;
import com.jevra.server.profile.ProfileAccessScope;
import com.jevra.server.profile.ProfileAccessScope.Scope;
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
import java.util.Set;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

/**
 * 그래프 검색 ({@code POST /api/graph/search}, 챗봇 조회). 모든 목적에서 로그인 사용자의 조회 범위 밖 직원은
 * 결과·그래프·랭킹 근거에 나오지 않는다 (HR·PM 전사, 팀장 담당 팀원과 본인, 직원 본인).
 */
@Service
public class GraphSearchService {
    private static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");
    private static final int ALL = Integer.MAX_VALUE;

    private final GraphSearchRepository repository;
    private final TeamMemberRepository teamMembers;
    private final ProfileAccessScope accessScope;

    public GraphSearchService(GraphSearchRepository repository, TeamMemberRepository teamMembers,
                              ProfileAccessScope accessScope) {
        this.repository = repository;
        this.teamMembers = teamMembers;
        this.accessScope = accessScope;
    }

    /**
     * @param viewer 로그인 사용자. 이 사용자의 조회 범위 안에서만 찾는다.
     *               단기 지원은 그중에서도 이 사용자가 맡은 팀원 안에서만 찾는다.
     */
    public GraphSearchResponse search(GraphSearchRequest request, Viewer viewer) {
        Filters filters = request.filters() == null ? Filters.EMPTY : request.filters();
        Target target = request.target() == null ? Target.EMPTY : request.target();
        rejectInverted(filters.period(), "filters.period");
        rejectInverted(filters.availability(), "filters.availability");
        rejectInvertedCareer(filters.minCareerYears(), filters.maxCareerYears());
        Scope scope = accessScope.resolve(viewer);
        return switch (request.intent()) {
            case "employee_search" ->
                    found(withEvidence(searchEmployees(scope, filters, target, request.resultLimit())));
            case "similar_experience" ->
                    found(withEvidence(searchSimilar(scope, filters, target, request.resultLimit())));
            // 프로젝트는 누구나 보고, 참여자 목록에서만 범위 밖 직원을 뺀다.
            case "project_review" -> found(repository.execute(
                    Query.PROJECT_REVIEW, conditions(scope, filters, target, request.resultLimit())));
            case "employee_detail" -> employeeDetail(scope, requiredEmployeeId(target));
            case "short_term_support" -> shortTermSupport(viewer, filters, target, request.resultLimit());
            // 투입 일정, 조직, 직급 데이터가 생기면 연결한다.
            case "available_staff", "growth_check", "skill_distribution" -> GraphSearchResponse.planned();
            default -> throw badRequest("Unsupported intent");
        };
    }

    private GraphSearchResponse found(List<Map<String, Object>> results) {
        return GraphSearchResponse.of(results, graph(results));
    }

    /** 범위 밖 직원은 없는 사람처럼 빈 결과로 답한다. */
    private GraphSearchResponse employeeDetail(Scope scope, String employeeId) {
        if (!scope.allows(employeeId)) {
            return found(List.of());
        }
        return found(repository.execute(Query.EMPLOYEE_DETAIL, Map.of("employeeId", employeeId)));
    }

    /**
     * 팀장이 지금 맡은 팀의 현재 팀원 안에서 투입 가능한 사람을 찾는다 (팀 결정 11·12).
     * 다른 팀 직원은 조건이 맞아도 결과와 그래프에 나오지 않는다.
     */
    private GraphSearchResponse shortTermSupport(Viewer viewer, Filters filters, Target target, int limit) {
        if (viewer == null || !viewer.isTeamLead()) {
            return GraphSearchResponse.noTeam(GraphSearchResponse.NOT_TEAM_LEAD);
        }
        List<String> members = teamMembers.currentMembers(viewer.employeeId());
        if (members.isEmpty()) {
            return GraphSearchResponse.noTeam(GraphSearchResponse.NO_TEAM_MEMBERS);
        }
        // 팀원은 팀장의 조회 범위 안에 있다.
        var parameters = conditions(Scope.of(Set.copyOf(members)), filters, target, limit);
        // 시점을 말하지 않았으면 이번 달에 보낼 수 있는 사람이다.
        if (parameters.get("availableBy") == null) {
            parameters.put("availableBy", YearMonth.now(SEOUL).toString());
        }
        return found(withEvidence(repository.execute(Query.EMPLOYEE_SEARCH, parameters)));
    }

    private List<Map<String, Object>> searchEmployees(Scope scope, Filters filters, Target target, int limit) {
        return repository.execute(Query.EMPLOYEE_SEARCH, conditions(scope, filters, target, limit));
    }

    private List<Map<String, Object>> searchSimilar(Scope scope, Filters filters, Target target, int limit) {
        if (isBlank(target.similarToProjectId())) {
            return searchEmployees(scope, filters, target, limit);
        }
        var parameters = new HashMap<String, Object>();
        parameters.put("projectId", target.similarToProjectId().strip());
        parameters.put("limit", limit);
        // 다른 조건도 있으면 그 조건에 맞는 사람(이미 조회 범위 안) 안에서, 없으면 조회 범위 안에서 찾는다.
        boolean filtered = !filters.equals(Filters.EMPTY) || !isBlank(target.employeeName());
        parameters.put("employeeIds", filtered
                ? employeeIds(searchEmployees(scope, filters, target, ALL)) : scope.cypherEmployeeIds());
        return repository.execute(Query.PROJECT_RECOMMENDATION, parameters);
    }

    private static Map<String, Object> conditions(Scope scope, Filters filters, Target target, int limit) {
        Map<String, Object> parameters = new LinkedHashMap<>();
        parameters.put("skillIds", ids(filters.skillIds()));
        parameters.put("memberSkillIds", ids(filters.memberSkillIds()));
        parameters.put("personSkills", skillGroups(filters.personSkills()));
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
        parameters.put("maxCareerYears", filters.maxCareerYears());
        parameters.put("periodFrom", filters.period() == null ? null : text(filters.period().from()));
        parameters.put("periodTo", filters.period() == null ? null : text(filters.period().to()));
        parameters.put("availableBy", availableBy(filters.availability()));
        String today = LocalDate.now(SEOUL).toString();
        parameters.put("endedBefore", "ended".equals(filters.projectStatus()) ? today : null);
        parameters.put("ongoingAt", "ongoing".equals(filters.projectStatus()) ? today : null);
        parameters.put("employeeName", isBlank(target.employeeName()) ? null : target.employeeName().strip());
        // 조회 범위. null이면 전체 직원이다.
        parameters.put("employeeIds", scope.cypherEmployeeIds());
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

    private static List<List<String>> skillGroups(List<List<String>> groups) {
        if (groups == null) {
            return List.of();
        }
        return groups.stream()
                .filter(Objects::nonNull)
                .map(GraphSearchService::ids)
                .filter(group -> !group.isEmpty())
                .toList();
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

    /** 경력 범위는 반개구간 [min, max) (min 이상, max 미만)이므로 min >= max는 성립할 수 없다. */
    private static void rejectInvertedCareer(Integer minCareerYears, Integer maxCareerYears) {
        if (minCareerYears != null && maxCareerYears != null && minCareerYears >= maxCareerYears) {
            throw badRequest("filters.minCareerYears must be less than filters.maxCareerYears");
        }
    }

    private static ResponseStatusException badRequest(String message) {
        return new ResponseStatusException(HttpStatus.BAD_REQUEST, message);
    }
}
