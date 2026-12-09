package com.jevra.server.employee;

import com.jevra.server.employee.dto.EmployeeDetailResponse;
import com.jevra.server.employee.dto.EmployeeSearchResponse;
import com.jevra.server.profile.ProfileAccessScope;
import com.jevra.server.profile.ProfileFileException;
import com.jevra.server.user.Role;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.ZoneId;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * AI 에이전트용 RDB 기반 직원 검색 서비스 ({@code POST /api/v1/employees/search}, #143, JEV-206).
 *
 * <p>규칙은 {@code JevRA-AI/src/chatbot/search.py} 및 AI 요청서(2026-12-07)를 따른다.
 * 모르는 조건 칸은 400이 아니라 {@code unapplied}로 반환하고,
 * 값이 잘못된 조건만 {@code 400 CLIENT_VALIDATION_ERROR} + {@code field}로 거절한다.
 */
@Service
@Transactional(readOnly = true)
public class EmployeeSearchService {

    private static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");
    private static final YearMonth OPEN_END = YearMonth.of(9999, 12);
    private static final Pattern STRICT_DATE = Pattern.compile("^[0-9]{4}-(0[1-9]|1[0-2])-[0-9]{2}$");
    private static final Pattern MONTH_OR_DATE = Pattern.compile("^[0-9]{4}-(0[1-9]|1[0-2])(?:-[0-9]{2})?$");
    private static final Set<String> PROJECT_ID_FIELDS = Set.of(
            "skillIds", "roleIds", "domainIds", "clientIds", "projectIds"
    );

    private final JdbcClient jdbcClient;
    private final ProfileAccessScope accessScope;
    private final EmployeeQueryService employeeQueryService;

    public EmployeeSearchService(
            JdbcClient jdbcClient,
            ProfileAccessScope accessScope,
            EmployeeQueryService employeeQueryService
    ) {
        this.jdbcClient = jdbcClient;
        this.accessScope = accessScope;
        this.employeeQueryService = employeeQueryService;
    }

    public EmployeeSearchResponse search(Jwt jwt, Map<String, Object> rawBody) {
        ParsedRequest req = parseRequest(rawBody == null ? Map.of() : rawBody);
        ProfileAccessScope.Scope scope = accessScope.resolve(jwt);

        Set<String> myTeamIds = null;
        if (req.myTeam()) {
            myTeamIds = resolveRequesterTeamIds(jwt);
            if (myTeamIds.isEmpty()) {
                throw ProfileFileException.badRequest(
                        "NO_TEAM",
                        "요청자에게 소속된 팀이 없어 myTeam 조건을 적용할 수 없습니다."
                );
            }
        }

        ProjectReference reference = req.similarToProjectId() == null
                ? null
                : loadProjectReference(req.similarToProjectId());

        if (scope.isEmpty()) {
            return new EmployeeSearchResponse(List.of(), req.applied(), req.unapplied(), List.of());
        }

        // 순서: 1) 권한 범위 → 2) myTeam → 3) 이름/사번 → 4) 경력
        List<EmployeeQueryService.EmployeeSummaryRow> candidates = loadCandidateSummaries(
                scope, myTeamIds, req.minCareerYears(), req.maxCareerYears()
        );
        if (req.employeeName() != null) {
            String wanted = req.employeeName().toLowerCase(Locale.ROOT);
            candidates = candidates.stream()
                    .filter(row -> matchesEmployeeName(row, wanted))
                    .toList();
        }
        if (!req.teamIds().isEmpty()) {
            candidates = candidates.stream()
                    .filter(row -> row.teamId() != null && req.teamIds().contains(row.teamId()))
                    .toList();
        }
        if (candidates.isEmpty()) {
            return new EmployeeSearchResponse(List.of(), req.applied(), req.unapplied(), List.of());
        }

        List<String> candidateIds = candidates.stream()
                .map(EmployeeQueryService.EmployeeSummaryRow::employeeId)
                .toList();
        Map<String, List<EmployeeDetailResponse.JobSkillsetItem>> jobSkillsetsByEmp =
                employeeQueryService.loadJobSkillsetsByEmployee(candidateIds);
        Map<String, List<EmployeeDetailResponse.CurrentSkillItem>> currentSkillsByEmp =
                employeeQueryService.loadCurrentSkillsByEmployee(candidateIds);

        // 무거운 참여이력(participations)을 읽기 전에 가벼운 보유기술·직무·스킬셋 조건으로 후보를 먼저 줄인다.
        if (!req.memberSkillIds().isEmpty() || !req.jobIds().isEmpty() || !req.skillsetIds().isEmpty()) {
            candidates = candidates.stream()
                    .filter(row -> matchesLightweightProfileFilters(
                            row.employeeId(), req, currentSkillsByEmp, jobSkillsetsByEmp))
                    .toList();
            if (candidates.isEmpty()) {
                return new EmployeeSearchResponse(List.of(), req.applied(), req.unapplied(), List.of());
            }
            candidateIds = candidates.stream()
                    .map(EmployeeQueryService.EmployeeSummaryRow::employeeId)
                    .toList();
        }

        Map<String, List<EmployeeDetailResponse.CertificationItem>> preloadedCertsByEmp = null;
        if (!req.certificationIds().isEmpty()) {
            preloadedCertsByEmp = employeeQueryService.loadCertificationsByEmployee(candidateIds);
            Map<String, List<EmployeeDetailResponse.CertificationItem>> certsLookup = preloadedCertsByEmp;
            candidates = candidates.stream()
                    .filter(row -> certsLookup.getOrDefault(row.employeeId(), List.of()).stream()
                            .map(EmployeeDetailResponse.CertificationItem::certificationId)
                            .anyMatch(req.certificationIds()::contains))
                    .toList();
            if (candidates.isEmpty()) {
                return new EmployeeSearchResponse(List.of(), req.applied(), req.unapplied(), List.of());
            }
            candidateIds = candidates.stream()
                    .map(EmployeeQueryService.EmployeeSummaryRow::employeeId)
                    .toList();
        }

        Map<String, List<EmployeeDetailResponse.ParticipationItem>> participationsByEmp =
                employeeQueryService.loadParticipationsByEmployee(candidateIds);

        YearMonth askedYm = YearMonth.from(req.askedAt());
        boolean narrowApplied = reference != null || req.projectStatus() != null || req.period() != null;

        List<EmployeeQueryService.EmployeeSummaryRow> matched = new ArrayList<>();
        int unknownAvailability = 0;
        int malformed = 0;

        for (EmployeeQueryService.EmployeeSummaryRow candidate : candidates) {
            String empId = candidate.employeeId();
            List<EmployeeDetailResponse.ParticipationItem> rawParts =
                    participationsByEmp.getOrDefault(empId, List.of());

            List<TimedParticipation> timedParts = parseParticipations(rawParts);
            if (timedParts == null) {
                malformed++;
                continue;
            }

            // 5) availability
            if (req.availability() != null) {
                if (timedParts.isEmpty() || timedParts.stream().anyMatch(p -> p.start() == null)) {
                    unknownAvailability++;
                    continue;
                }
                if (timedParts.stream().anyMatch(p -> overlaps(p.start(), p.end(), req.availability()))) {
                    continue;
                }
            }

            // 6) 비슷한 프로젝트 · projectStatus · period 로 프로젝트 좁히기
            List<TimedParticipation> narrowed = timedParts;
            if (reference != null) {
                narrowed = narrowed.stream()
                        .filter(p -> sharesRelation(p.item(), reference))
                        .toList();
            }
            if ("ended".equals(req.projectStatus())) {
                narrowed = narrowed.stream()
                        .filter(p -> p.start() != null && !p.start().isAfter(askedYm) && p.end().isBefore(askedYm))
                        .toList();
            } else if ("ongoing".equals(req.projectStatus())) {
                narrowed = narrowed.stream()
                        .filter(p -> p.start() != null && !p.start().isAfter(askedYm) && !p.end().isBefore(askedYm))
                        .toList();
            }
            if (req.period() != null) {
                narrowed = narrowed.stream()
                        .filter(p -> p.start() != null && overlaps(p.start(), p.end(), req.period()))
                        .toList();
            }
            if (narrowApplied && narrowed.isEmpty()) {
                continue;
            }

            // 7) ID 조건 (sameProject=true면 보유기술을 제외하고 프로젝트 하나 안에서 모두 만족)
            List<EmployeeDetailResponse.CurrentSkillItem> currentSkills =
                    currentSkillsByEmp.getOrDefault(empId, List.of());
            boolean idMatched;
            if (req.sameProject()) {
                idMatched = narrowed.stream()
                        .anyMatch(p -> matchesIdConditions(extractValues(Set.of(), List.of(p)), req));
            } else {
                Set<String> heldSkills = new LinkedHashSet<>();
                for (EmployeeDetailResponse.CurrentSkillItem skill : currentSkills) {
                    if (skill.memberSkillId() != null && !skill.memberSkillId().isBlank()) {
                        heldSkills.add(skill.memberSkillId());
                    }
                }
                idMatched = matchesIdConditions(extractValues(heldSkills, narrowed), req);
            }

            if (idMatched) {
                matched.add(candidate);
            }
        }

        List<EmployeeDetailResponse> items = employeeQueryService.assembleEmployeeDetails(
                matched, jobSkillsetsByEmp, currentSkillsByEmp, participationsByEmp, preloadedCertsByEmp
        );

        List<String> notes = new ArrayList<>();
        if (unknownAvailability > 0) {
            notes.add("투입 가능 여부를 확인할 수 없는 " + unknownAvailability + "명을 제외했습니다.");
        }
        if (malformed > 0) {
            notes.add("상세 데이터 형식이 잘못된 " + malformed + "명을 제외했습니다.");
        }

        return new EmployeeSearchResponse(items, req.applied(), req.unapplied(), List.copyOf(notes));
    }

    private static boolean matchesLightweightProfileFilters(
            String empId,
            ParsedRequest req,
            Map<String, List<EmployeeDetailResponse.CurrentSkillItem>> currentSkillsByEmp,
            Map<String, List<EmployeeDetailResponse.JobSkillsetItem>> jobSkillsetsByEmp
    ) {
        if (!req.memberSkillIds().isEmpty()) {
            boolean hasMemberSkill = currentSkillsByEmp.getOrDefault(empId, List.of()).stream()
                    .map(EmployeeDetailResponse.CurrentSkillItem::memberSkillId)
                    .anyMatch(req.memberSkillIds()::contains);
            if (!hasMemberSkill) {
                return false;
            }
        }
        if (!req.jobIds().isEmpty() || !req.skillsetIds().isEmpty()) {
            List<EmployeeDetailResponse.JobSkillsetItem> jobSkillsets =
                    jobSkillsetsByEmp.getOrDefault(empId, List.of());
            if (!req.jobIds().isEmpty()) {
                boolean hasJob = jobSkillsets.stream()
                        .map(EmployeeDetailResponse.JobSkillsetItem::jobId)
                        .anyMatch(req.jobIds()::contains);
                if (!hasJob) {
                    return false;
                }
            }
            if (!req.skillsetIds().isEmpty()) {
                boolean hasSkillset = jobSkillsets.stream()
                        .map(EmployeeDetailResponse.JobSkillsetItem::skillsetId)
                        .anyMatch(req.skillsetIds()::contains);
                if (!hasSkillset) {
                    return false;
                }
            }
        }
        return true;
    }

    private Set<String> resolveRequesterTeamIds(Jwt jwt) {
        String requesterEmployeeId = ProfileAccessScope.extractEmployeeId(jwt);
        if (requesterEmployeeId == null) {
            return Set.of();
        }
        Set<String> teamIds = new LinkedHashSet<>();
        jdbcClient.sql("""
                SELECT COALESCE(cur_om.team_id, e.current_team_id) AS team_id
                FROM employee e
                LEFT JOIN LATERAL (
                    SELECT om.team_id
                    FROM organization_membership om
                    WHERE om.employee_id = e.id
                      AND om.is_current = TRUE
                      AND om.is_active = TRUE
                    ORDER BY om.is_primary DESC, om.start_date DESC
                    LIMIT 1
                ) cur_om ON TRUE
                WHERE e.id = ?
                  AND COALESCE(cur_om.team_id, e.current_team_id) IS NOT NULL
                """)
                .param(requesterEmployeeId)
                .query(String.class)
                .optional()
                .ifPresent(id -> {
                    if (id != null && !id.isBlank()) {
                        teamIds.add(id);
                    }
                });

        Role role = ProfileAccessScope.extractRole(jwt);
        if (role == Role.TEAM_LEAD) {
            List<String> ledTeams = jdbcClient.sql("""
                    SELECT id
                    FROM team
                    WHERE leader_employee_id = ?
                    ORDER BY id ASC
                    """)
                    .param(requesterEmployeeId)
                    .query(String.class)
                    .list();
            teamIds.addAll(ledTeams);
        }
        return Set.copyOf(teamIds);
    }

    private ProjectReference loadProjectReference(String projectId) {
        Long exists = jdbcClient.sql("SELECT COUNT(*) FROM project WHERE id = ?")
                .param(projectId)
                .query(Long.class)
                .single();
        if (exists == null || exists == 0L) {
            throw invalidField(
                    "target.similarToProjectId",
                    "기준 프로젝트를 찾을 수 없습니다: " + projectId
            );
        }
        Set<String> clientIds = Set.copyOf(jdbcClient.sql("""
                SELECT DISTINCT client_id
                FROM project_client
                WHERE project_id = ?
                  AND is_active = TRUE
                """)
                .param(projectId)
                .query(String.class)
                .list());
        Set<String> domainIds = Set.copyOf(jdbcClient.sql("""
                SELECT DISTINCT domain_id
                FROM project_domain
                WHERE project_id = ?
                  AND is_active = TRUE
                """)
                .param(projectId)
                .query(String.class)
                .list());
        if (clientIds.isEmpty() && domainIds.isEmpty()) {
            throw invalidField(
                    "target.similarToProjectId",
                    "기준 프로젝트의 고객사·도메인 정보가 없습니다: " + projectId
            );
        }
        return new ProjectReference(clientIds, domainIds);
    }

    private List<EmployeeQueryService.EmployeeSummaryRow> loadCandidateSummaries(
            ProfileAccessScope.Scope scope,
            Set<String> myTeamIds,
            BigDecimal minCareerYears,
            BigDecimal maxCareerYears
    ) {
        StringBuilder sql = new StringBuilder("""
                SELECT e.id AS employee_id,
                       e.display_name,
                       t.id AS team_id,
                       t.name AS team_name,
                       pc.total_years,
                       pc.tenure_years
                FROM employee e
                LEFT JOIN LATERAL (
                    SELECT om.team_id
                    FROM organization_membership om
                    WHERE om.employee_id = e.id
                      AND om.is_current = TRUE
                      AND om.is_active = TRUE
                    ORDER BY om.is_primary DESC, om.start_date DESC
                    LIMIT 1
                ) cur_om ON TRUE
                LEFT JOIN team t ON t.id = COALESCE(cur_om.team_id, e.current_team_id)
                LEFT JOIN profile_career pc ON pc.employee_id = e.id
                WHERE 1 = 1
                """);
        List<Object> params = new ArrayList<>();
        EmployeeQueryService.appendScopeClause(sql, params, scope, "e.id");

        if (myTeamIds != null) {
            List<String> sortedTeams = List.copyOf(myTeamIds);
            sql.append(" AND COALESCE(cur_om.team_id, e.current_team_id) IN (")
                    .append(EmployeeQueryService.placeholders(sortedTeams.size()))
                    .append(")");
            params.addAll(sortedTeams);
        }
        if (minCareerYears != null || maxCareerYears != null) {
            sql.append(" AND pc.total_years IS NOT NULL");
            if (minCareerYears != null) {
                sql.append(" AND pc.total_years >= ?");
                params.add(minCareerYears);
            }
            if (maxCareerYears != null) {
                sql.append(" AND pc.total_years <= ?");
                params.add(maxCareerYears);
            }
        }
        sql.append(" ORDER BY e.id ASC");

        return jdbcClient.sql(sql.toString())
                .params(params)
                .query((rs, rowNum) -> new EmployeeQueryService.EmployeeSummaryRow(
                        rs.getString("employee_id"),
                        rs.getString("display_name"),
                        rs.getString("team_id"),
                        rs.getString("team_name"),
                        rs.getBigDecimal("total_years"),
                        rs.getBigDecimal("tenure_years"),
                        rs.getObject("total_years") != null || rs.getObject("tenure_years") != null
                ))
                .list();
    }

    private static boolean matchesEmployeeName(EmployeeQueryService.EmployeeSummaryRow row, String wantedLower) {
        if (row.employeeId() != null && row.employeeId().trim().toLowerCase(Locale.ROOT).equals(wantedLower)) {
            return true;
        }
        return row.name() != null && row.name().trim().toLowerCase(Locale.ROOT).equals(wantedLower);
    }

    private static List<TimedParticipation> parseParticipations(
            List<EmployeeDetailResponse.ParticipationItem> items
    ) {
        if (items.isEmpty()) {
            return List.of();
        }
        List<TimedParticipation> out = new ArrayList<>(items.size());
        for (EmployeeDetailResponse.ParticipationItem item : items) {
            YearMonth start;
            YearMonth end;
            try {
                start = resolveStartMonth(item);
                end = resolveEndMonth(item);
            } catch (DateTimeParseException e) {
                return null;
            }
            if (start != null && start.isAfter(end)) {
                return null;
            }
            out.add(new TimedParticipation(item, start, end));
        }
        return out;
    }

    private static YearMonth resolveStartMonth(EmployeeDetailResponse.ParticipationItem item) {
        if (item.startDate() != null) {
            return YearMonth.from(item.startDate());
        }
        if (item.startMonth() != null && !item.startMonth().isBlank()) {
            return YearMonth.parse(item.startMonth().trim());
        }
        return null;
    }

    private static YearMonth resolveEndMonth(EmployeeDetailResponse.ParticipationItem item) {
        if (item.isOngoing()) {
            return OPEN_END;
        }
        if (item.endDate() != null) {
            return YearMonth.from(item.endDate());
        }
        if (item.endMonth() != null && !item.endMonth().isBlank()) {
            return YearMonth.parse(item.endMonth().trim());
        }
        return OPEN_END;
    }

    private static boolean overlaps(YearMonth start, YearMonth end, MonthSpan span) {
        return !start.isAfter(span.to()) && !end.isBefore(span.from());
    }

    private static boolean sharesRelation(EmployeeDetailResponse.ParticipationItem item, ProjectReference ref) {
        for (EmployeeDetailResponse.ParticipationClientItem client : item.clients()) {
            if (ref.clientIds().contains(client.clientId())) {
                return true;
            }
        }
        for (EmployeeDetailResponse.ParticipationDomainItem domain : item.domains()) {
            if (ref.domainIds().contains(domain.domainId())) {
                return true;
            }
        }
        return false;
    }

    private static IdValues extractValues(Set<String> heldStandardSkills, List<TimedParticipation> parts) {
        Set<String> skillIds = new LinkedHashSet<>(heldStandardSkills);
        Set<String> roleIds = new LinkedHashSet<>();
        Set<String> domainIds = new LinkedHashSet<>();
        Set<String> clientIds = new LinkedHashSet<>();
        Set<String> projectIds = new LinkedHashSet<>();

        for (TimedParticipation timed : parts) {
            EmployeeDetailResponse.ParticipationItem p = timed.item();
            if (p.projectId() != null) {
                projectIds.add(p.projectId());
            }
            for (EmployeeDetailResponse.ParticipationSkillItem s : p.skills()) {
                if (s.skillId() != null) {
                    skillIds.add(s.skillId());
                }
            }
            for (EmployeeDetailResponse.ParticipationRoleItem r : p.roles()) {
                if (r.roleId() != null) {
                    roleIds.add(r.roleId());
                }
            }
            for (EmployeeDetailResponse.ParticipationDomainItem d : p.domains()) {
                if (d.domainId() != null) {
                    domainIds.add(d.domainId());
                }
            }
            for (EmployeeDetailResponse.ParticipationClientItem c : p.clients()) {
                if (c.clientId() != null) {
                    clientIds.add(c.clientId());
                }
            }
        }
        return new IdValues(skillIds, roleIds, domainIds, clientIds, projectIds);
    }

    private static boolean matchesIdConditions(IdValues values, ParsedRequest req) {
        if (!values.skillIds().containsAll(req.skillIds())) {
            return false;
        }
        if (!req.roleIds().isEmpty() && !intersects(values.roleIds(), req.roleIds())) {
            return false;
        }
        if (!values.domainIds().containsAll(req.domainIds())) {
            return false;
        }
        if (!values.clientIds().containsAll(req.clientIds())) {
            return false;
        }
        if (!values.projectIds().containsAll(req.projectIds())) {
            return false;
        }
        for (Map<String, List<String>> group : req.anyOf()) {
            boolean groupMatched = false;
            for (Map.Entry<String, List<String>> entry : group.entrySet()) {
                if (intersects(values.get(entry.getKey()), entry.getValue())) {
                    groupMatched = true;
                    break;
                }
            }
            if (!groupMatched) {
                return false;
            }
        }
        for (List<String> skillGroup : req.personSkills()) {
            if (!intersects(values.skillIds(), skillGroup)) {
                return false;
            }
        }
        return true;
    }

    private static boolean intersects(Set<String> available, Collection<String> wanted) {
        for (String id : wanted) {
            if (available.contains(id)) {
                return true;
            }
        }
        return false;
    }

    private static ParsedRequest parseRequest(Map<String, Object> body) {
        List<EmployeeSearchResponse.Unapplied> unapplied = new ArrayList<>();
        LocalDate askedAt = LocalDate.now(SEOUL);
        Map<?, ?> rawFilters = Map.of();
        Map<?, ?> rawTarget = Map.of();

        for (Map.Entry<String, Object> entry : body.entrySet()) {
            String key = entry.getKey();
            Object value = entry.getValue();
            if (value == null) {
                continue;
            }
            switch (key) {
                case "askedAt" -> askedAt = parseStrictDate(value, "askedAt");
                case "filters" -> {
                    if (!(value instanceof Map<?, ?> map)) {
                        throw invalidField("filters", "객체여야 합니다.");
                    }
                    rawFilters = map;
                }
                case "target" -> {
                    if (!(value instanceof Map<?, ?> map)) {
                        throw invalidField("target", "객체여야 합니다.");
                    }
                    rawTarget = map;
                }
                default -> unapplied.add(new EmployeeSearchResponse.Unapplied(key, "UNSUPPORTED"));
            }
        }

        Map<String, Object> appliedFilters = new LinkedHashMap<>();
        List<String> skillIds = List.of();
        List<String> roleIds = List.of();
        List<String> domainIds = List.of();
        List<String> clientIds = List.of();
        List<String> projectIds = List.of();
        List<String> jobIds = List.of();
        List<String> skillsetIds = List.of();
        List<String> memberSkillIds = List.of();
        List<String> certificationIds = List.of();
        List<String> teamIds = List.of();
        List<Map<String, List<String>>> anyOf = List.of();
        List<List<String>> personSkills = List.of();
        BigDecimal minCareerYears = null;
        BigDecimal maxCareerYears = null;
        MonthSpan period = null;
        MonthSpan availability = null;
        String projectStatus = null;
        boolean sameProject = false;
        boolean myTeam = false;

        for (Map.Entry<?, ?> entry : rawFilters.entrySet()) {
            String key = String.valueOf(entry.getKey());
            Object value = entry.getValue();
            if (value == null) {
                continue;
            }
            String field = "filters." + key;
            switch (key) {
                case "skillIds" -> {
                    skillIds = parseIdList(value, field);
                    appliedFilters.put(key, skillIds);
                }
                case "roleIds" -> {
                    roleIds = parseIdList(value, field);
                    appliedFilters.put(key, roleIds);
                }
                case "domainIds" -> {
                    domainIds = parseIdList(value, field);
                    appliedFilters.put(key, domainIds);
                }
                case "clientIds" -> {
                    clientIds = parseIdList(value, field);
                    appliedFilters.put(key, clientIds);
                }
                case "projectIds" -> {
                    projectIds = parseIdList(value, field);
                    appliedFilters.put(key, projectIds);
                }
                case "jobIds" -> {
                    jobIds = parseIdList(value, field);
                    appliedFilters.put(key, jobIds);
                }
                case "skillsetIds" -> {
                    skillsetIds = parseIdList(value, field);
                    appliedFilters.put(key, skillsetIds);
                }
                case "memberSkillIds" -> {
                    memberSkillIds = parseIdList(value, field);
                    appliedFilters.put(key, memberSkillIds);
                }
                case "certificationIds" -> {
                    certificationIds = parseIdList(value, field);
                    appliedFilters.put(key, certificationIds);
                }
                case "teamIds" -> {
                    teamIds = parseIdList(value, field);
                    appliedFilters.put(key, teamIds);
                }
                case "anyOf" -> {
                    anyOf = parseAnyOf(value);
                    appliedFilters.put(key, anyOf);
                }
                case "personSkills" -> {
                    personSkills = parsePersonSkills(value);
                    appliedFilters.put(key, personSkills);
                }
                case "minCareerYears" -> {
                    minCareerYears = parseNonNegativeNumber(value, field);
                    appliedFilters.put(key, value);
                }
                case "maxCareerYears" -> {
                    maxCareerYears = parseNonNegativeNumber(value, field);
                    appliedFilters.put(key, value);
                }
                case "careerScope" -> {
                    if (!(value instanceof String s) || !"total".equals(s)) {
                        throw invalidField(field, "지금은 전체 경력(total)만 지원합니다.");
                    }
                    appliedFilters.put(key, s);
                }
                case "period" -> {
                    period = parseSpan(value, field);
                    appliedFilters.put(key, period.toAppliedMap());
                }
                case "availability" -> {
                    availability = parseSpan(value, field);
                    appliedFilters.put(key, availability.toAppliedMap());
                }
                case "projectStatus" -> {
                    if (!(value instanceof String s) || (!"ended".equals(s) && !"ongoing".equals(s))) {
                        throw invalidField(field, "ended 또는 ongoing이어야 합니다.");
                    }
                    projectStatus = s;
                    appliedFilters.put(key, projectStatus);
                }
                case "sameProject" -> {
                    if (!(value instanceof Boolean b)) {
                        throw invalidField(field, "true 또는 false여야 합니다.");
                    }
                    sameProject = b;
                    if (sameProject) {
                        appliedFilters.put(key, true);
                    }
                }
                case "myTeam" -> {
                    if (!(value instanceof Boolean b)) {
                        throw invalidField(field, "true 또는 false여야 합니다.");
                    }
                    myTeam = b;
                    if (myTeam) {
                        appliedFilters.put(key, true);
                    }
                }
                default -> unapplied.add(new EmployeeSearchResponse.Unapplied(key, "UNSUPPORTED"));
            }
        }

        if (minCareerYears != null && maxCareerYears != null && minCareerYears.compareTo(maxCareerYears) > 0) {
            throw invalidField("filters.minCareerYears", "minCareerYears는 maxCareerYears보다 클 수 없습니다.");
        }

        Map<String, Object> appliedTarget = new LinkedHashMap<>();
        String employeeName = null;
        String similarToProjectId = null;

        for (Map.Entry<?, ?> entry : rawTarget.entrySet()) {
            String key = String.valueOf(entry.getKey());
            Object value = entry.getValue();
            if (value == null) {
                continue;
            }
            String field = "target." + key;
            switch (key) {
                case "employeeName" -> {
                    employeeName = parseNonBlankString(value, field);
                    appliedTarget.put(key, employeeName);
                }
                case "similarToProjectId" -> {
                    similarToProjectId = parseNonBlankString(value, field);
                    appliedTarget.put(key, similarToProjectId);
                }
                default -> unapplied.add(new EmployeeSearchResponse.Unapplied(field, "UNSUPPORTED"));
            }
        }

        return new ParsedRequest(
                askedAt,
                skillIds,
                roleIds,
                domainIds,
                clientIds,
                projectIds,
                jobIds,
                skillsetIds,
                memberSkillIds,
                certificationIds,
                teamIds,
                anyOf,
                personSkills,
                minCareerYears,
                maxCareerYears,
                period,
                availability,
                projectStatus,
                sameProject,
                myTeam,
                employeeName,
                similarToProjectId,
                new EmployeeSearchResponse.Applied(appliedFilters, appliedTarget),
                List.copyOf(unapplied)
        );
    }

    private static List<String> parseIdList(Object raw, String field) {
        if (!(raw instanceof List<?> list) || list.isEmpty()) {
            throw invalidField(field, "비어 있지 않은 문자열 목록이어야 합니다.");
        }
        LinkedHashSet<String> result = new LinkedHashSet<>();
        for (Object item : list) {
            if (!(item instanceof String s) || s.isBlank()) {
                throw invalidField(field, "비어 있지 않은 문자열 목록이어야 합니다.");
            }
            result.add(s.trim());
        }
        return List.copyOf(result);
    }

    private static List<Map<String, List<String>>> parseAnyOf(Object raw) {
        if (!(raw instanceof List<?> list) || list.isEmpty()) {
            throw invalidField("filters.anyOf", "비어 있지 않은 {ID 칸: [ID…]} 묶음 목록이어야 합니다.");
        }
        List<Map<String, List<String>>> groups = new ArrayList<>(list.size());
        for (int i = 0; i < list.size(); i++) {
            Object item = list.get(i);
            String groupField = "filters.anyOf[" + i + "]";
            if (!(item instanceof Map<?, ?> map) || map.isEmpty()) {
                throw invalidField(groupField, "비어 있지 않은 객체여야 합니다.");
            }
            Map<String, List<String>> parsedGroup = new LinkedHashMap<>();
            for (Map.Entry<?, ?> entry : map.entrySet()) {
                String key = String.valueOf(entry.getKey());
                if (!PROJECT_ID_FIELDS.contains(key)) {
                    throw invalidField(
                            groupField + "." + key,
                            "anyOf 묶음 키는 skillIds, roleIds, domainIds, clientIds, projectIds만 허용됩니다."
                    );
                }
                parsedGroup.put(key, parseIdList(entry.getValue(), groupField + "." + key));
            }
            groups.add(parsedGroup);
        }
        return List.copyOf(groups);
    }

    private static List<List<String>> parsePersonSkills(Object raw) {
        if (!(raw instanceof List<?> list) || list.isEmpty()) {
            throw invalidField("filters.personSkills", "비어 있지 않은 OR 기술 그룹 목록이어야 합니다.");
        }
        List<List<String>> groups = new ArrayList<>(list.size());
        for (int i = 0; i < list.size(); i++) {
            groups.add(parseIdList(list.get(i), "filters.personSkills[" + i + "]"));
        }
        return List.copyOf(groups);
    }

    private static BigDecimal parseNonNegativeNumber(Object raw, String field) {
        if (!(raw instanceof Number number)) {
            throw invalidField(field, "0 이상의 유한한 숫자여야 합니다.");
        }
        if (!Double.isFinite(number.doubleValue())) {
            throw invalidField(field, "0 이상의 유한한 숫자여야 합니다.");
        }
        BigDecimal bd;
        try {
            bd = number instanceof BigDecimal decimal ? decimal : new BigDecimal(number.toString());
        } catch (NumberFormatException e) {
            throw invalidField(field, "0 이상의 유한한 숫자여야 합니다.");
        }
        if (bd.compareTo(BigDecimal.ZERO) < 0) {
            throw invalidField(field, "0 이상의 숫자여야 합니다.");
        }
        return bd;
    }

    private static LocalDate parseStrictDate(Object raw, String field) {
        if (!(raw instanceof String s) || !STRICT_DATE.matcher(s).matches() || s.startsWith("0000")) {
            throw invalidField(field, "YYYY-MM-DD 형식의 유효한 날짜여야 합니다.");
        }
        try {
            return LocalDate.parse(s);
        } catch (DateTimeParseException e) {
            throw invalidField(field, "YYYY-MM-DD 형식의 유효한 날짜여야 합니다: " + s);
        }
    }

    private static MonthSpan parseSpan(Object raw, String field) {
        if (!(raw instanceof Map<?, ?> map) || map.size() != 2 || !map.containsKey("from") || !map.containsKey("to")) {
            throw invalidField(field, "from과 to만 포함한 객체여야 합니다.");
        }
        String rawFrom = parseMonthRaw(map.get("from"), field + ".from");
        String rawTo = parseMonthRaw(map.get("to"), field + ".to");
        YearMonth from = toYearMonth(rawFrom, field + ".from");
        YearMonth to = toYearMonth(rawTo, field + ".to");
        if (from.isAfter(to)) {
            throw invalidField(field, "기간의 시작(from)이 종료(to)보다 늦습니다.");
        }
        return new MonthSpan(from, to, rawFrom, rawTo);
    }

    private static String parseMonthRaw(Object raw, String field) {
        if (!(raw instanceof String s) || !MONTH_OR_DATE.matcher(s).matches() || s.startsWith("0000")) {
            throw invalidField(field, "YYYY-MM 또는 YYYY-MM-DD 형식이어야 합니다.");
        }
        return s;
    }

    private static YearMonth toYearMonth(String raw, String field) {
        try {
            if (raw.length() == 10) {
                return YearMonth.from(LocalDate.parse(raw));
            }
            return YearMonth.parse(raw);
        } catch (DateTimeParseException e) {
            throw invalidField(field, "유효한 날짜가 아닙니다: " + raw);
        }
    }

    private static String parseNonBlankString(Object raw, String field) {
        if (!(raw instanceof String s) || s.isBlank()) {
            throw invalidField(field, "비어 있지 않은 문자열이어야 합니다.");
        }
        return s.trim();
    }

    private static ProfileFileException invalidField(String field, String message) {
        return new ProfileFileException(
                HttpStatus.BAD_REQUEST,
                "CLIENT_VALIDATION_ERROR",
                field + ": " + message,
                Map.of("field", field)
        );
    }

    private record MonthSpan(YearMonth from, YearMonth to, String rawFrom, String rawTo) {
        Map<String, String> toAppliedMap() {
            Map<String, String> map = new LinkedHashMap<>();
            map.put("from", rawFrom);
            map.put("to", rawTo);
            return map;
        }
    }

    private record ProjectReference(Set<String> clientIds, Set<String> domainIds) {
    }

    private record TimedParticipation(
            EmployeeDetailResponse.ParticipationItem item,
            YearMonth start,
            YearMonth end
    ) {
    }

    private record IdValues(
            Set<String> skillIds,
            Set<String> roleIds,
            Set<String> domainIds,
            Set<String> clientIds,
            Set<String> projectIds
    ) {
        Set<String> get(String field) {
            return switch (field) {
                case "skillIds" -> skillIds;
                case "roleIds" -> roleIds;
                case "domainIds" -> domainIds;
                case "clientIds" -> clientIds;
                case "projectIds" -> projectIds;
                default -> Set.of();
            };
        }
    }

    private record ParsedRequest(
            LocalDate askedAt,
            List<String> skillIds,
            List<String> roleIds,
            List<String> domainIds,
            List<String> clientIds,
            List<String> projectIds,
            List<String> jobIds,
            List<String> skillsetIds,
            List<String> memberSkillIds,
            List<String> certificationIds,
            List<String> teamIds,
            List<Map<String, List<String>>> anyOf,
            List<List<String>> personSkills,
            BigDecimal minCareerYears,
            BigDecimal maxCareerYears,
            MonthSpan period,
            MonthSpan availability,
            String projectStatus,
            boolean sameProject,
            boolean myTeam,
            String employeeName,
            String similarToProjectId,
            EmployeeSearchResponse.Applied applied,
            List<EmployeeSearchResponse.Unapplied> unapplied
    ) {
    }
}
