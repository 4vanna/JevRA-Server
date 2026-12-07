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
import com.jevra.server.standard.StandardNameResolver;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Random;
import java.util.Set;
import java.util.function.Function;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

/**
 * 그래프 검색 (챗봇 질의 {@code POST /api/v1/chat} 안에서 호출, 별도 HTTP 주소 없음). 모든 목적에서 로그인 사용자의 조회 범위 밖 직원은
 * 결과·그래프·랭킹 근거에 나오지 않는다 (HR·PM 전사, 팀장 담당 팀원과 본인, 직원 본인).
 */
@Service
public class GraphSearchService {
    private static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");
    private static final int ALL = Integer.MAX_VALUE;

    private final GraphSearchRepository repository;
    private final TeamMemberRepository teamMembers;
    private final ProfileAccessScope accessScope;
    private final Function<Collection<String>, Map<String, String>> nameResolver;
    /** 성장 점검 비교군 순서를 섞는다. */
    private final Random random = new Random();

    @Autowired
    public GraphSearchService(GraphSearchRepository repository, TeamMemberRepository teamMembers,
                              ProfileAccessScope accessScope, StandardNameResolver standardNameResolver) {
        this(repository, teamMembers, accessScope, standardNameResolver::resolve);
    }

    public GraphSearchService(GraphSearchRepository repository, TeamMemberRepository teamMembers,
                              ProfileAccessScope accessScope) {
        this(repository, teamMembers, accessScope, ignored -> Map.of());
    }

    GraphSearchService(GraphSearchRepository repository, TeamMemberRepository teamMembers,
                       ProfileAccessScope accessScope,
                       Function<Collection<String>, Map<String, String>> nameResolver) {
        this.repository = repository;
        this.teamMembers = teamMembers;
        this.accessScope = accessScope;
        this.nameResolver = nameResolver;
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
            case "available_staff" -> availableStaff(scope, filters, target, request.resultLimit());
            case "growth_check" -> growthCheck(scope, filters, target);
            case "skill_distribution" -> skillDistribution(scope, filters, target, request.resultLimit());
            default -> throw badRequest("Unsupported intent");
        };
    }

    /**
     * 역량 분포(skill_distribution, 막대그래프용): 조건에 맞는 조회 범위 내 직원들의 기술·역할·도메인·고객사·직무·스킬셋별
     * 보유/참여 인원 수를 직원당 1회씩 집계한다. 조건이 비어 있으면 조회 범위 전체를 집계한다.
     */
    private GraphSearchResponse skillDistribution(Scope scope, Filters filters, Target target, int limit) {
        List<Map<String, Object>> matched = repository.execute(
                Query.EMPLOYEE_SEARCH, conditions(scope, filters, target, ALL));
        List<String> employeeIds = matched.stream()
                .map(row -> row.get("employeeId"))
                .filter(String.class::isInstance)
                .map(String.class::cast)
                .distinct()
                .toList();
        if (employeeIds.isEmpty()) {
            return GraphSearchResponse.distributed(List.of(), distributionMap(
                    0, List.of(), List.of(), List.of(), List.of(), List.of(), List.of()));
        }

        var params = conditions(Scope.of(Set.copyOf(employeeIds)), filters, target, ALL);
        List<Map<String, Object>> rows = repository.execute(Query.SKILL_DISTRIBUTION, params);

        var employeeSkills = new ArrayList<Set<String>>();
        var roleCounts = new LinkedHashMap<String, Integer>();
        var domainCounts = new LinkedHashMap<String, Integer>();
        var clientCounts = new LinkedHashMap<String, Integer>();
        var jobCounts = new LinkedHashMap<String, Integer>();
        var skillsetCounts = new LinkedHashMap<String, Integer>();
        var fallbackNames = new LinkedHashMap<String, String>();

        for (var row : rows) {
            var skills = new LinkedHashSet<String>();
            var roles = new LinkedHashSet<String>();
            var domains = new LinkedHashSet<String>();
            var clients = new LinkedHashSet<String>();
            var jobs = new LinkedHashSet<String>();
            var skillsets = new LinkedHashSet<String>();

            addStrings(jobs, row.get("jobIds"));
            addStrings(skillsets, row.get("skillsetIds"));
            for (var profileSkill : maps(row.get("profileSkills"))) {
                if (profileSkill.get("id") instanceof String id && !id.isBlank()) {
                    skills.add(id);
                    if (profileSkill.get("name") instanceof String name && !name.isBlank()) {
                        fallbackNames.putIfAbsent(id, name);
                    }
                }
            }
            for (var part : maps(row.get("participations"))) {
                addStrings(skills, part.get("skillIds"));
                addStrings(roles, part.get("roleIds"));
                addStrings(domains, part.get("domainIds"));
                for (var client : maps(part.get("clients"))) {
                    if (client.get("id") instanceof String id && !id.isBlank()) {
                        clients.add(id);
                        if (client.get("name") instanceof String name && !name.isBlank()) {
                            fallbackNames.putIfAbsent(id, name);
                        }
                    }
                }
            }

            employeeSkills.add(skills);
            incrementAll(roleCounts, roles);
            incrementAll(domainCounts, domains);
            incrementAll(clientCounts, clients);
            incrementAll(jobCounts, jobs);
            incrementAll(skillsetCounts, skillsets);
        }

        var allIds = new LinkedHashSet<String>();
        employeeSkills.forEach(allIds::addAll);
        allIds.addAll(roleCounts.keySet());
        allIds.addAll(domainCounts.keySet());
        allIds.addAll(clientCounts.keySet());
        allIds.addAll(jobCounts.keySet());
        allIds.addAll(skillsetCounts.keySet());
        Map<String, String> resolvedNames = nameResolver.apply(allIds);
        Map<String, Integer> skillCounts = countSkillsByName(employeeSkills, resolvedNames, fallbackNames);

        List<Map<String, Object>> skillsBars = toBars(skillCounts, resolvedNames, fallbackNames, limit);
        List<Map<String, Object>> rolesBars = toBars(roleCounts, resolvedNames, fallbackNames, limit);
        List<Map<String, Object>> domainsBars = toBars(domainCounts, resolvedNames, fallbackNames, limit);
        List<Map<String, Object>> clientsBars = toBars(clientCounts, resolvedNames, fallbackNames, limit);
        List<Map<String, Object>> jobsBars = toBars(jobCounts, resolvedNames, fallbackNames, limit);
        List<Map<String, Object>> skillsetsBars = toBars(skillsetCounts, resolvedNames, fallbackNames, limit);

        return GraphSearchResponse.distributed(skillsBars, distributionMap(
                rows.size(), skillsBars, rolesBars, domainsBars, clientsBars, jobsBars, skillsetsBars));
    }

    private static Map<String, Object> distributionMap(
            int totalEmployees,
            List<Map<String, Object>> skills,
            List<Map<String, Object>> roles,
            List<Map<String, Object>> domains,
            List<Map<String, Object>> clients,
            List<Map<String, Object>> jobs,
            List<Map<String, Object>> skillsets) {
        var distribution = new LinkedHashMap<String, Object>();
        distribution.put("totalEmployees", totalEmployees);
        distribution.put("skills", skills);
        distribution.put("roles", roles);
        distribution.put("domains", domains);
        distribution.put("clients", clients);
        distribution.put("jobs", jobs);
        distribution.put("skillsets", skillsets);
        return distribution;
    }

    private static List<Map<String, Object>> toBars(
            Map<String, Integer> counts, Map<String, String> resolvedNames,
            Map<String, String> fallbackNames, int limit) {
        return counts.entrySet().stream()
                .sorted(Comparator.<Map.Entry<String, Integer>>comparingInt(Map.Entry::getValue).reversed()
                        .thenComparing(Map.Entry::getKey))
                .limit(limit)
                .map(entry -> {
                    String id = entry.getKey();
                    String name = resolvedNames.getOrDefault(id, fallbackNames.getOrDefault(id, id));
                    var bar = new LinkedHashMap<String, Object>();
                    bar.put("id", id);
                    bar.put("name", name);
                    bar.put("count", entry.getValue());
                    return (Map<String, Object>) bar;
                })
                .toList();
    }

    private static void addStrings(Set<String> target, Object value) {
        if (value instanceof List<?> list) {
            for (Object item : list) {
                if (item instanceof String text && !text.isBlank()) {
                    target.add(text);
                }
            }
        }
    }

    /**
     * 같은 기술이 프로젝트 기술(S###)과 보유기술(MS###)로 번호가 나뉘어 있으므로(예: Java = S001·MS132·MS160)
     * 이름(앞뒤 공백 제거·대소문자 무시)이 같으면 막대 하나로 합치고 직원당 1회만 센다.
     * 막대의 대표 번호는 표준 기술(S###)을 우선하며, 직원 상세(employee-detail.cypher)와 같은 규칙이다.
     */
    private static Map<String, Integer> countSkillsByName(
            List<Set<String>> employeeSkills, Map<String, String> resolvedNames, Map<String, String> fallbackNames) {
        var keyById = new HashMap<String, String>();
        var representativeByKey = new HashMap<String, String>();
        for (var skills : employeeSkills) {
            for (String id : skills) {
                String key = keyById.computeIfAbsent(id, skillId -> resolvedNames
                        .getOrDefault(skillId, fallbackNames.getOrDefault(skillId, skillId))
                        .strip().toLowerCase(Locale.ROOT));
                representativeByKey.merge(key, id, GraphSearchService::preferredSkillId);
            }
        }
        var counts = new LinkedHashMap<String, Integer>();
        for (var skills : employeeSkills) {
            var representatives = new LinkedHashSet<String>();
            for (String id : skills) {
                representatives.add(representativeByKey.get(keyById.get(id)));
            }
            incrementAll(counts, representatives);
        }
        return counts;
    }

    private static String preferredSkillId(String left, String right) {
        boolean leftStandard = left.startsWith("S");
        if (leftStandard != right.startsWith("S")) {
            return leftStandard ? left : right;
        }
        return left.compareTo(right) <= 0 ? left : right;
    }

    private static void incrementAll(Map<String, Integer> counts, Set<String> ids) {
        for (String id : ids) {
            counts.merge(id, 1, Integer::sum);
        }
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

    /**
     * 신규 프로젝트에 투입할 수 있는 사람을 조회 범위 전체에서 찾는다 (#120, JEV-174).
     * 투입 일정 데이터가 없어 단기 지원과 같이 참여 기록의 진행 여부와 종료일로 그 달에 비어 있는지 추정한다.
     */
    private GraphSearchResponse availableStaff(Scope scope, Filters filters, Target target, int limit) {
        var parameters = conditions(scope, filters, target, limit);
        // 시점을 말하지 않았으면 이번 달에 투입할 수 있는 사람이다.
        if (parameters.get("availableBy") == null) {
            parameters.put("availableBy", YearMonth.now(SEOUL).toString());
        }
        return found(withEvidence(repository.execute(Query.EMPLOYEE_SEARCH, parameters)));
    }

    /**
     * 성장 점검: 대상 직원의 숙련도를 전사에서 같은 기술을 가진 직원들과 비교할 자료를 만든다 (판정은 앱이 한다).
     *
     * <p>보유기술을 물었으면 그 보유기술 숙련도(1~3)와 총 경력으로, 아니면 스킬셋 숙련도(1~5)와 그 직무 경력으로 비교한다.
     * 스킬셋은 물은 것 중 대상이 가진 것, 없으면 대상의 직무 경력이 가장 긴 것이다.
     * 조회 범위 밖 직원은 누구인지 알 수 없게 경력(1년 단위)과 숙련도만 보내고, 순서는 매번 섞는다.
     */
    private GraphSearchResponse growthCheck(Scope scope, Filters filters, Target target) {
        if (isBlank(target.employeeName())) {
            // 이름이 없으면 조회 범위 전체가 걸려 직원 목록이 나간다. 대상을 못 찾은 것으로 본다.
            return found(List.of());
        }
        // 대상은 이름으로만 찾는다. 다른 조건(물은 기술 등)으로 걸러내면 그 기술이 없는 대상을 못 찾는다.
        var found = repository.execute(Query.EMPLOYEE_SEARCH, conditions(scope, Filters.EMPTY, target, ALL));
        if (found.size() != 1) {
            // 같은 이름이 여럿이면 챗봇이 되묻는다. 없거나 범위 밖이면 빈 결과다.
            return found(found);
        }
        Map<String, Object> employee = found.get(0);
        String employeeId = (String) employee.get("employeeId");
        var profile = repository.execute(Query.GROWTH_CHECK_TARGET, Map.of("employeeId", employeeId));
        if (profile.isEmpty()) {
            return found(List.of());
        }
        var row = profile.get(0);
        var results = List.<Map<String, Object>>of(employee);

        if (!ids(filters.memberSkillIds()).isEmpty()) {
            // 보유기술을 물었으면 그 기술로만 비교한다. 보유자가 없다고 스킬셋으로 바꾸면 물은 것과 다른 비교가 된다.
            var memberSkill = memberSkillBasis(filters, employeeId, row);
            return GraphSearchResponse.compared(results, memberSkill == null
                    ? notEnough("MEMBER_SKILL", null, NO_HOLDERS)
                    : memberSkill.compare(scope, employeeId, row, random));
        }
        var skillset = skillsetBasis(filters, row);
        if (skillset == null) {
            return GraphSearchResponse.compared(results, notEnough(null, null, NO_LEVEL));
        }
        return GraphSearchResponse.compared(results, skillset.compare(scope, employeeId, row, random));
    }

    /** 비교군이 이보다 적으면 범위 밖 직원을 짐작할 수 있어 비교하지 않는다. */
    static final int MIN_HOLDERS = 5;
    static final String TOO_FEW_HOLDERS = "같은 기술을 가진 사람이 적어서 비교할 수 없어요.";
    static final String NO_LEVEL = "이 직원은 비교할 숙련도 정보가 없어요.";
    public static final String NO_HOLDERS = "물어본 기술을 가진 사람이 없어서 비교할 수 없어요.";
    public static final String NO_CAREER = "이 직원은 비교할 경력 정보가 없어요.";

    /** 비교 기준 하나. {@code targetLevel}이 0이면 대상은 그 보유기술이 없다. */
    private record Basis(String kind, String id, String jobId, Double targetYears,
                         int targetLevel, String targetGrade, List<Map<String, Object>> holders) {

        Map<String, Object> compare(Scope scope, String employeeId, Map<String, Object> row, Random random) {
            if (targetYears == null) {
                // 비교군도 경력이 없는 사람은 빼므로, 대상도 경력이 없으면 같은 축에 놓을 수 없다.
                return notEnough(kind, skillset(), NO_CAREER);
            }
            var others = holders.stream().filter(holder -> !employeeId.equals(holder.get("employeeId"))).toList();
            if (others.size() < MIN_HOLDERS) {
                return notEnough(kind, skillset(), TOO_FEW_HOLDERS);
            }
            var points = new ArrayList<Map<String, Object>>();
            for (var holder : others) {
                double years = ((Number) holder.get("years")).doubleValue();
                int level = ((Number) holder.get("level")).intValue();
                var point = new LinkedHashMap<String, Object>();
                if (scope.allows((String) holder.get("employeeId"))) {
                    point.put("id", holder.get("employeeId"));
                    point.put("name", holder.get("name"));
                    point.put("years", oneDecimal(years));
                    point.put("level", level);
                    point.put("grade", holder.get("grade"));
                } else {
                    // 범위 밖: 누구인지 알 수 없게 ID·이름·직무등급을 빼고 경력은 1년 단위로 반올림한다.
                    point.put("years", (int) Math.round(years));
                    point.put("level", level);
                }
                points.add(point);
            }
            Collections.shuffle(points, random);
            var target = new LinkedHashMap<String, Object>();
            target.put("id", employeeId);
            target.put("name", row.get("name"));
            target.put("years", oneDecimal(targetYears));
            target.put("level", targetLevel);
            target.put("grade", targetGrade);
            var compare = new LinkedHashMap<String, Object>();
            compare.put("status", "OK");
            compare.put("basis", kind);
            compare.put("skillset", skillset());
            compare.put("target", target);
            compare.put("holders", List.copyOf(points));
            return compare;
        }

        Map<String, Object> skillset() {
            var skillset = new LinkedHashMap<String, Object>();
            skillset.put("id", id);
            skillset.put("jobId", jobId);
            return skillset;
        }
    }

    private static Map<String, Object> notEnough(String kind, Map<String, Object> skillset, String message) {
        var compare = new LinkedHashMap<String, Object>();
        compare.put("status", "NOT_ENOUGH");
        compare.put("message", message);
        compare.put("basis", kind);
        compare.put("skillset", skillset);
        compare.put("target", null);
        compare.put("holders", List.of());
        return compare;
    }

    /** 물은 보유기술 중 전사에 숙련도가 있는 첫 번째. 하나도 없으면 null이다. 대상이 없으면 숙련도 0으로 둔다. */
    private Basis memberSkillBasis(Filters filters, String employeeId, Map<String, Object> row) {
        for (String id : ids(filters.memberSkillIds())) {
            var holders = holders("MEMBER_SKILL", id);
            if (holders.isEmpty()) {
                continue;
            }
            int level = maps(row.get("memberSkills")).stream()
                    .filter(skill -> id.equals(skill.get("memberSkillId")))
                    .map(skill -> ((Number) skill.get("proficiency")).intValue()).findFirst().orElse(0);
            Double years = row.get("careerYears") instanceof Number value ? value.doubleValue() : null;
            return new Basis("MEMBER_SKILL", id, null, years, level, null, holders);
        }
        return null;
    }

    /** 물은 스킬셋 중 대상이 가진 것, 없으면 대상의 직무 경력이 가장 긴 스킬셋. */
    private Basis skillsetBasis(Filters filters, Map<String, Object> row) {
        var skillsets = maps(row.get("skillsets"));
        if (skillsets.isEmpty()) {
            return null;
        }
        var asked = ids(filters.skillsetIds());
        var chosen = skillsets.stream().filter(skillset -> asked.contains(skillset.get("skillsetId"))).findFirst()
                .orElseGet(() -> skillsets.stream().max(Comparator
                        .comparingInt((Map<String, Object> skillset) -> skillset.get("careerMonths")
                                instanceof Number months ? months.intValue() : -1)
                        .thenComparingInt(skillset -> ((Number) skillset.get("level")).intValue())).orElseThrow());
        String id = (String) chosen.get("skillsetId");
        Double years = chosen.get("careerMonths") instanceof Number months ? months.doubleValue() / 12 : null;
        return new Basis("SKILLSET", id, (String) chosen.get("jobId"), years,
                ((Number) chosen.get("level")).intValue(), (String) chosen.get("jobGradeId"),
                holders("SKILLSET", id));
    }

    private List<Map<String, Object>> holders(String basis, String id) {
        return repository.execute(Query.GROWTH_CHECK_HOLDERS, Map.of("basis", basis, "id", id));
    }

    private static double oneDecimal(double value) {
        return Math.round(value * 10) / 10.0;
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> maps(Object value) {
        return value instanceof List<?> list ? list.stream().filter(Map.class::isInstance)
                .map(item -> (Map<String, Object>) item).toList() : List.of();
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
