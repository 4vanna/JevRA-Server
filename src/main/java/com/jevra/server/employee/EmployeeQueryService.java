package com.jevra.server.employee;

import com.jevra.server.employee.dto.AvailabilityStatus;
import com.jevra.server.employee.dto.EmployeeAvailabilityResponse;
import com.jevra.server.employee.dto.EmployeeDetailResponse;
import com.jevra.server.employee.dto.EmployeeListResponse;
import com.jevra.server.profile.ProfileAccessScope;
import com.jevra.server.profile.ProfileFileException;
import java.math.BigDecimal;
import java.sql.Date;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 직원 목록(API-034), 통합 프로필 상세 모달(API-035), PM 투입 가능 여부 조회(API-036) 서비스 (#109, JEV-169).
 */
@Service
@Transactional(readOnly = true)
public class EmployeeQueryService {

    private static final int MAX_PAGE_SIZE = 100;
    private static final int MAX_TOP_SKILLS = 5;

    private final JdbcClient jdbcClient;
    private final ProfileAccessScope accessScope;

    public EmployeeQueryService(JdbcClient jdbcClient, ProfileAccessScope accessScope) {
        this.jdbcClient = jdbcClient;
        this.accessScope = accessScope;
    }

    /** API-034: 권한 범위 내 직원 목록 조회. */
    public EmployeeListResponse listEmployees(Jwt jwt, String q, String teamId, int page, int size) {
        validatePagination(page, size);
        ProfileAccessScope.Scope scope = accessScope.resolve(jwt);
        if (scope.isEmpty()) {
            return new EmployeeListResponse(List.of(), page, size, 0);
        }

        StringBuilder where = new StringBuilder(" WHERE 1 = 1");
        List<Object> params = new ArrayList<>();
        appendScopeClause(where, params, scope, "e.id");

        String trimmedQ = trimToNull(q);
        if (trimmedQ != null) {
            where.append(" AND (LOWER(e.id) LIKE LOWER(?) OR LOWER(e.display_name) LIKE LOWER(?))");
            String pattern = "%" + trimmedQ + "%";
            params.add(pattern);
            params.add(pattern);
        }

        String trimmedTeamId = trimToNull(teamId);
        if (trimmedTeamId != null) {
            where.append(" AND COALESCE(cur_om.team_id, e.current_team_id) = ?");
            params.add(trimmedTeamId);
        }

        String fromClause = """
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
                """;

        Long total = jdbcClient.sql("SELECT COUNT(*) " + fromClause + where)
                .params(params)
                .query(Long.class)
                .single();
        long totalElements = total == null ? 0L : total;
        if (totalElements == 0) {
            return new EmployeeListResponse(List.of(), page, size, 0);
        }

        List<Object> pageParams = new ArrayList<>(params);
        pageParams.add(size);
        pageParams.add((long) page * size);

        List<EmployeeSummaryRow> rows = jdbcClient.sql("""
                SELECT e.id AS employee_id,
                       e.display_name,
                       t.id AS team_id,
                       t.name AS team_name,
                       pc.total_years
                """ + fromClause + where + """
                 ORDER BY e.id ASC
                 LIMIT ? OFFSET ?
                """)
                .params(pageParams)
                .query((rs, rowNum) -> new EmployeeSummaryRow(
                        rs.getString("employee_id"),
                        rs.getString("display_name"),
                        rs.getString("team_id"),
                        rs.getString("team_name"),
                        rs.getBigDecimal("total_years")
                ))
                .list();

        List<String> employeeIds = rows.stream().map(EmployeeSummaryRow::employeeId).toList();
        Map<String, List<String>> topSkillsByEmployee = loadTopSkills(employeeIds);

        List<EmployeeListResponse.Item> items = rows.stream()
                .map(row -> new EmployeeListResponse.Item(
                        row.employeeId(),
                        row.name(),
                        row.teamId(),
                        row.teamName(),
                        row.totalYears(),
                        topSkillsByEmployee.getOrDefault(row.employeeId(), List.of())
                ))
                .toList();

        return new EmployeeListResponse(items, page, size, totalElements);
    }

    /** API-035: 직원 통합 프로필 상세 조회 (전처리 상세 + 검토 중 배지 항목). */
    public EmployeeDetailResponse getEmployeeDetail(Jwt jwt, String employeeId) {
        String targetId = trimToNull(employeeId);
        if (targetId == null) {
            throw ProfileFileException.badRequest("CLIENT_VALIDATION_ERROR", "employeeId는 필수입니다.");
        }

        EmployeeSummaryRow employee = jdbcClient.sql("""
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
                WHERE e.id = ?
                """)
                .param(targetId)
                .query((rs, rowNum) -> new EmployeeSummaryRow(
                        rs.getString("employee_id"),
                        rs.getString("display_name"),
                        rs.getString("team_id"),
                        rs.getString("team_name"),
                        rs.getBigDecimal("total_years"),
                        rs.getBigDecimal("tenure_years"),
                        rs.getObject("total_years") != null || rs.getObject("tenure_years") != null
                ))
                .optional()
                .orElseThrow(() -> ProfileFileException.employeeNotFound(targetId));

        ProfileAccessScope.Scope scope = accessScope.resolve(jwt);
        if (!scope.allows(targetId)) {
            throw ProfileFileException.forbidden("해당 구성원의 프로필에 접근할 권한이 없습니다.");
        }

        EmployeeDetailResponse.TeamSummary currentTeam = employee.teamId() == null
                ? null
                : new EmployeeDetailResponse.TeamSummary(employee.teamId(), employee.teamName());
        EmployeeDetailResponse.CareerSummary career = employee.hasCareer()
                ? new EmployeeDetailResponse.CareerSummary(employee.totalYears(), employee.tenureYears())
                : null;

        List<EmployeeDetailResponse.JobSkillsetItem> jobSkillsets = loadJobSkillsets(targetId);
        List<EmployeeDetailResponse.CurrentSkillItem> currentSkills = loadCurrentSkills(targetId);
        List<EmployeeDetailResponse.ParticipationItem> participations = loadParticipations(targetId);
        List<EmployeeDetailResponse.CoreCompetencyItem> coreCompetencies = loadCoreCompetencies(targetId);
        List<EmployeeDetailResponse.CertificationItem> certifications = loadCertifications(targetId);
        List<EmployeeDetailResponse.ExpertActivityItem> expertActivities = loadExpertActivities(targetId);
        List<EmployeeDetailResponse.AwardItem> awards = loadAwards(targetId);
        List<EmployeeDetailResponse.PendingReviewItem> pendingReviewItems = loadPendingReviewItems(targetId);

        return new EmployeeDetailResponse(
                employee.employeeId(),
                employee.name(),
                currentTeam,
                career,
                jobSkillsets,
                currentSkills,
                participations,
                coreCompetencies,
                certifications,
                expertActivities,
                awards,
                pendingReviewItems
        );
    }

    /** API-036: PM 투입 가능 여부 조회 (participation 기간 비교 + 기술 합집합 필터). */
    public EmployeeAvailabilityResponse getAvailability(
            Jwt jwt,
            String startDateRaw,
            String endDateRaw,
            String startMonthRaw,
            String endMonthRaw,
            List<String> skillIds,
            String teamId,
            String statusRaw,
            int page,
            int size
    ) {
        validatePagination(page, size);
        QueryWindow window = parseQueryWindow(startDateRaw, endDateRaw, startMonthRaw, endMonthRaw);
        AvailabilityStatus statusFilter = parseAvailabilityStatus(statusRaw);
        List<String> normalizedSkillIds = normalizeSkillIds(skillIds);

        ProfileAccessScope.Scope scope = accessScope.resolve(jwt);
        if (scope.isEmpty()) {
            return new EmployeeAvailabilityResponse(window.startDate(), window.endDate(), List.of(), page, size, 0);
        }

        List<EmployeeSummaryRow> candidates = loadAvailabilityCandidates(scope, trimToNull(teamId), normalizedSkillIds);
        if (candidates.isEmpty()) {
            return new EmployeeAvailabilityResponse(window.startDate(), window.endDate(), List.of(), page, size, 0);
        }

        List<String> candidateIds = candidates.stream().map(EmployeeSummaryRow::employeeId).toList();
        Map<String, List<AvailabilityParticipationRow>> participationsByEmp = loadActiveRealParticipations(candidateIds);
        Set<String> pendingScheduleEmpIds = loadEmployeesWithPendingProjectReview(candidateIds);
        Set<String> activeConfirmedProfileEmpIds = loadEmployeesWithActiveConfirmedProfile(candidateIds);

        List<EmployeeAvailabilityResponse.Item> evaluated = new ArrayList<>();
        for (EmployeeSummaryRow candidate : candidates) {
            EmployeeAvailabilityResponse.Item item = evaluateEmployeeAvailability(
                    candidate,
                    participationsByEmp.getOrDefault(candidate.employeeId(), List.of()),
                    pendingScheduleEmpIds.contains(candidate.employeeId()),
                    activeConfirmedProfileEmpIds.contains(candidate.employeeId()),
                    window
            );
            if (statusFilter == null || item.status() == statusFilter) {
                evaluated.add(item);
            }
        }

        long totalElements = evaluated.size();
        int fromIndex = page * size;
        List<EmployeeAvailabilityResponse.Item> paged = fromIndex >= evaluated.size()
                ? List.of()
                : evaluated.subList(fromIndex, Math.min(fromIndex + size, evaluated.size()));

        return new EmployeeAvailabilityResponse(
                window.startDate(),
                window.endDate(),
                paged,
                page,
                size,
                totalElements
        );
    }

    private Map<String, List<String>> loadTopSkills(List<String> employeeIds) {
        if (employeeIds.isEmpty()) {
            return Map.of();
        }
        Map<String, LinkedHashSet<String>> grouped = new LinkedHashMap<>();

        // 1) 활성 보유기술 우선 (HIGH > MEDIUM > LOW > NULL)
        jdbcClient.sql("""
                SELECT es.employee_id, msc.skill_name
                FROM employee_skill es
                JOIN member_skill_catalog msc ON msc.id = es.member_skill_id
                WHERE es.is_active = TRUE
                  AND es.employee_id IN (""" + placeholders(employeeIds.size()) + """
                )
                ORDER BY es.employee_id ASC,
                         CASE es.proficiency
                             WHEN 'HIGH' THEN 1
                             WHEN 'MEDIUM' THEN 2
                             WHEN 'LOW' THEN 3
                             ELSE 4
                         END ASC,
                         msc.skill_name ASC
                """)
                .params(employeeIds)
                .query(rs -> {
                    String empId = rs.getString("employee_id");
                    String skillName = rs.getString("skill_name");
                    LinkedHashSet<String> set = grouped.computeIfAbsent(empId, ignored -> new LinkedHashSet<>());
                    if (set.size() < MAX_TOP_SKILLS) {
                        set.add(skillName);
                    }
                });

        // 2) 보유기술이 5개 미만인 직원은 활성 수행 프로젝트 기술(실제 수행 관계)로 보완
        jdbcClient.sql("""
                SELECT DISTINCT p.employee_id, s.name AS skill_name
                FROM participation p
                JOIN participation_skill ps ON ps.participation_id = p.id
                JOIN skill s ON s.id = ps.skill_id
                WHERE p.is_active = TRUE
                  AND p.relation_type IN ('DIRECT', 'COLLABORATION')
                  AND ps.relation_type IN ('DIRECT', 'COLLABORATION')
                  AND p.employee_id IN (""" + placeholders(employeeIds.size()) + """
                )
                ORDER BY p.employee_id ASC, s.name ASC
                """)
                .params(employeeIds)
                .query(rs -> {
                    String empId = rs.getString("employee_id");
                    String skillName = rs.getString("skill_name");
                    LinkedHashSet<String> set = grouped.computeIfAbsent(empId, ignored -> new LinkedHashSet<>());
                    if (set.size() < MAX_TOP_SKILLS) {
                        set.add(skillName);
                    }
                });

        Map<String, List<String>> result = new HashMap<>();
        grouped.forEach((empId, skills) -> result.put(empId, List.copyOf(skills)));
        return result;
    }

    private List<EmployeeDetailResponse.JobSkillsetItem> loadJobSkillsets(String employeeId) {
        return jdbcClient.sql("""
                SELECT ejs.id,
                       j.id AS job_id,
                       j.name AS job_name,
                       j.job_definition,
                       jg.id AS job_grade_id,
                       jg.name AS job_grade_name,
                       ss.id AS skillset_id,
                       ss.name AS skillset_name,
                       ss.skillset_scope,
                       ejs.source_kind,
                       ejs.level,
                       ejs.career_months,
                       ejs.granted_date,
                       ejs.description,
                       ejs.level_reason,
                       ejs.source_row_id,
                       ejs.decision_id
                FROM employee_job_skillset ejs
                JOIN job_grade jg ON jg.id = ejs.job_grade_id
                JOIN skillset ss ON ss.id = ejs.skillset_id
                JOIN job j ON j.id = ss.job_id
                WHERE ejs.employee_id = ?
                  AND ejs.is_active = TRUE
                ORDER BY ejs.level DESC, jg.sort_order DESC, ss.name ASC
                """)
                .param(employeeId)
                .query((rs, rowNum) -> new EmployeeDetailResponse.JobSkillsetItem(
                        rs.getString("id"),
                        rs.getString("job_id"),
                        rs.getString("job_name"),
                        rs.getString("job_definition"),
                        rs.getString("job_grade_id"),
                        rs.getString("job_grade_name"),
                        rs.getString("skillset_id"),
                        rs.getString("skillset_name"),
                        rs.getString("skillset_scope"),
                        rs.getString("source_kind"),
                        rs.getInt("level"),
                        rs.getObject("career_months") == null ? null : rs.getInt("career_months"),
                        toLocalDate(rs.getDate("granted_date")),
                        rs.getString("description"),
                        rs.getString("level_reason"),
                        rs.getString("source_row_id"),
                        rs.getString("decision_id")
                ))
                .list();
    }

    private List<EmployeeDetailResponse.CurrentSkillItem> loadCurrentSkills(String employeeId) {
        return jdbcClient.sql("""
                SELECT es.member_skill_id,
                       msc.skill_name,
                       tc.category AS tech_category,
                       msc.skill_id AS standard_skill_id,
                       es.proficiency,
                       es.decision_id
                FROM employee_skill es
                JOIN member_skill_catalog msc ON msc.id = es.member_skill_id
                JOIN tech_category tc ON tc.id = msc.tech_category_id
                WHERE es.employee_id = ?
                  AND es.is_active = TRUE
                ORDER BY CASE es.proficiency
                             WHEN 'HIGH' THEN 1
                             WHEN 'MEDIUM' THEN 2
                             WHEN 'LOW' THEN 3
                             ELSE 4
                         END ASC,
                         msc.skill_name ASC
                """)
                .param(employeeId)
                .query((rs, rowNum) -> new EmployeeDetailResponse.CurrentSkillItem(
                        rs.getString("member_skill_id"),
                        rs.getString("skill_name"),
                        rs.getString("tech_category"),
                        rs.getString("standard_skill_id"),
                        rs.getString("proficiency"),
                        rs.getString("decision_id")
                ))
                .list();
    }

    private List<EmployeeDetailResponse.ParticipationItem> loadParticipations(String employeeId) {
        List<ParticipationHeaderRow> headers = jdbcClient.sql("""
                SELECT p.id AS participation_id,
                       p.project_id,
                       pr.name AS project_name,
                       pr.business_type,
                       p.start_date,
                       p.end_date,
                       p.start_month,
                       p.end_month,
                       p.is_ongoing,
                       p.relation_type,
                       p.achievement,
                       p.source_row_id,
                       p.decision_id
                FROM participation p
                JOIN project pr ON pr.id = p.project_id
                WHERE p.employee_id = ?
                  AND p.is_active = TRUE
                ORDER BY p.is_ongoing DESC,
                         COALESCE(p.end_date, p.start_date) DESC NULLS LAST,
                         COALESCE(p.end_month, p.start_month) DESC NULLS LAST,
                         p.id ASC
                """)
                .param(employeeId)
                .query((rs, rowNum) -> new ParticipationHeaderRow(
                        rs.getString("participation_id"),
                        rs.getString("project_id"),
                        rs.getString("project_name"),
                        rs.getString("business_type"),
                        toLocalDate(rs.getDate("start_date")),
                        toLocalDate(rs.getDate("end_date")),
                        rs.getString("start_month"),
                        rs.getString("end_month"),
                        rs.getBoolean("is_ongoing"),
                        rs.getString("relation_type"),
                        rs.getString("achievement"),
                        rs.getString("source_row_id"),
                        rs.getString("decision_id")
                ))
                .list();

        if (headers.isEmpty()) {
            return List.of();
        }

        List<String> participationIds = headers.stream().map(ParticipationHeaderRow::participationId).toList();
        List<String> projectIds = headers.stream().map(ParticipationHeaderRow::projectId).distinct().toList();

        // 팀-결정사항 #9: participation_role / participation_skill은 반드시 participation.is_active = TRUE 조인 필터 강제
        Map<String, List<EmployeeDetailResponse.ParticipationRoleItem>> rolesByPart = new HashMap<>();
        jdbcClient.sql("""
                SELECT pr.participation_id, r.id AS role_id, r.name, pr.relation_type
                FROM participation_role pr
                JOIN participation p ON p.id = pr.participation_id AND p.is_active = TRUE
                JOIN role r ON r.id = pr.role_id
                WHERE pr.participation_id IN (""" + placeholders(participationIds.size()) + """
                )
                ORDER BY r.name ASC
                """)
                .params(participationIds)
                .query(rs -> {
                    rolesByPart.computeIfAbsent(rs.getString("participation_id"), ignored -> new ArrayList<>())
                            .add(new EmployeeDetailResponse.ParticipationRoleItem(
                                    rs.getString("role_id"),
                                    rs.getString("name"),
                                    rs.getString("relation_type")
                            ));
                });

        Map<String, List<EmployeeDetailResponse.ParticipationSkillItem>> skillsByPart = new HashMap<>();
        jdbcClient.sql("""
                SELECT ps.participation_id, s.id AS skill_id, s.name, ps.relation_type
                FROM participation_skill ps
                JOIN participation p ON p.id = ps.participation_id AND p.is_active = TRUE
                JOIN skill s ON s.id = ps.skill_id
                WHERE ps.participation_id IN (""" + placeholders(participationIds.size()) + """
                )
                ORDER BY s.name ASC
                """)
                .params(participationIds)
                .query(rs -> {
                    skillsByPart.computeIfAbsent(rs.getString("participation_id"), ignored -> new ArrayList<>())
                            .add(new EmployeeDetailResponse.ParticipationSkillItem(
                                    rs.getString("skill_id"),
                                    rs.getString("name"),
                                    rs.getString("relation_type")
                            ));
                });

        Map<String, List<String>> clientsByProject = new HashMap<>();
        jdbcClient.sql("""
                SELECT DISTINCT pc.project_id, c.name
                FROM project_client pc
                JOIN client c ON c.id = pc.client_id
                WHERE pc.is_active = TRUE
                  AND pc.project_id IN (""" + placeholders(projectIds.size()) + """
                )
                ORDER BY c.name ASC
                """)
                .params(projectIds)
                .query(rs -> {
                    clientsByProject
                            .computeIfAbsent(rs.getString("project_id"), ignored -> new ArrayList<>())
                            .add(rs.getString("name"));
                });

        Map<String, List<String>> domainsByProject = new HashMap<>();
        jdbcClient.sql("""
                SELECT DISTINCT pd.project_id, d.name
                FROM project_domain pd
                JOIN domain d ON d.id = pd.domain_id
                WHERE pd.is_active = TRUE
                  AND pd.project_id IN (""" + placeholders(projectIds.size()) + """
                )
                ORDER BY d.name ASC
                """)
                .params(projectIds)
                .query(rs -> {
                    domainsByProject
                            .computeIfAbsent(rs.getString("project_id"), ignored -> new ArrayList<>())
                            .add(rs.getString("name"));
                });

        return headers.stream()
                .map(h -> new EmployeeDetailResponse.ParticipationItem(
                        h.participationId(),
                        h.projectId(),
                        h.projectName(),
                        h.businessType(),
                        clientsByProject.getOrDefault(h.projectId(), List.of()),
                        domainsByProject.getOrDefault(h.projectId(), List.of()),
                        h.startDate(),
                        h.endDate(),
                        h.startMonth(),
                        h.endMonth(),
                        h.isOngoing(),
                        h.relationType(),
                        h.achievement(),
                        rolesByPart.getOrDefault(h.participationId(), List.of()),
                        skillsByPart.getOrDefault(h.participationId(), List.of()),
                        h.sourceRowId(),
                        h.decisionId()
                ))
                .toList();
    }

    private List<EmployeeDetailResponse.CoreCompetencyItem> loadCoreCompetencies(String employeeId) {
        return jdbcClient.sql("""
                SELECT id, sentence, source_row_id
                FROM core_competency
                WHERE employee_id = ?
                  AND is_active = TRUE
                ORDER BY id ASC
                """)
                .param(employeeId)
                .query((rs, rowNum) -> new EmployeeDetailResponse.CoreCompetencyItem(
                        rs.getString("id"),
                        rs.getString("sentence"),
                        rs.getString("source_row_id")
                ))
                .list();
    }

    private List<EmployeeDetailResponse.CertificationItem> loadCertifications(String employeeId) {
        return jdbcClient.sql("""
                SELECT ec.id,
                       ec.certification_id,
                       cm.name,
                       cm.cert_type,
                       cm.issuer,
                       ec.acquired_date,
                       ec.decision_id
                FROM employee_certification ec
                JOIN certification_master cm ON cm.id = ec.certification_id
                WHERE ec.employee_id = ?
                  AND ec.is_active = TRUE
                ORDER BY ec.acquired_date DESC NULLS LAST, cm.name ASC
                """)
                .param(employeeId)
                .query((rs, rowNum) -> new EmployeeDetailResponse.CertificationItem(
                        rs.getString("id"),
                        rs.getString("certification_id"),
                        rs.getString("name"),
                        rs.getString("cert_type"),
                        rs.getString("issuer"),
                        toLocalDate(rs.getDate("acquired_date")),
                        rs.getString("decision_id")
                ))
                .list();
    }

    private List<EmployeeDetailResponse.ExpertActivityItem> loadExpertActivities(String employeeId) {
        return jdbcClient.sql("""
                SELECT id, title, scope, activity_type, start_date, end_date, description, source_row_id
                FROM expert_activity
                WHERE employee_id = ?
                  AND is_active = TRUE
                ORDER BY start_date DESC NULLS LAST, id ASC
                """)
                .param(employeeId)
                .query((rs, rowNum) -> new EmployeeDetailResponse.ExpertActivityItem(
                        rs.getString("id"),
                        rs.getString("title"),
                        rs.getString("scope"),
                        rs.getString("activity_type"),
                        toLocalDate(rs.getDate("start_date")),
                        toLocalDate(rs.getDate("end_date")),
                        rs.getString("description"),
                        rs.getString("source_row_id")
                ))
                .list();
    }

    private List<EmployeeDetailResponse.AwardItem> loadAwards(String employeeId) {
        return jdbcClient.sql("""
                SELECT id, title, award_date, awarded_by, reason, source_row_id
                FROM award
                WHERE employee_id = ?
                  AND is_active = TRUE
                ORDER BY award_date DESC NULLS LAST, id ASC
                """)
                .param(employeeId)
                .query((rs, rowNum) -> new EmployeeDetailResponse.AwardItem(
                        rs.getString("id"),
                        rs.getString("title"),
                        toLocalDate(rs.getDate("award_date")),
                        rs.getString("awarded_by"),
                        rs.getString("reason"),
                        rs.getString("source_row_id")
                ))
                .list();
    }

    private List<EmployeeDetailResponse.PendingReviewItem> loadPendingReviewItems(String employeeId) {
        return jdbcClient.sql("""
                SELECT dl.id AS decision_id,
                       pf.id AS file_id,
                       dl.source_row_id,
                       sr.line,
                       sr.section,
                       dl.source_field,
                       dl.entity_type,
                       dl.raw_text,
                       dl.hr_reason,
                       dl.confidence
                FROM decision_log dl
                JOIN source_row sr ON sr.id = dl.source_row_id
                JOIN profile_file pf ON pf.id = sr.file_id
                WHERE sr.employee_id = ?
                  AND dl.is_latest = TRUE
                  AND dl.status = 'REVIEW_REQUIRED'
                  AND (pf.is_active = TRUE OR pf.status = 'REVIEW_REQUIRED')
                ORDER BY pf.version DESC, sr.line ASC, dl.fragment_index ASC
                """)
                .param(employeeId)
                .query((rs, rowNum) -> new EmployeeDetailResponse.PendingReviewItem(
                        rs.getString("decision_id"),
                        rs.getString("file_id"),
                        rs.getString("source_row_id"),
                        rs.getInt("line"),
                        rs.getString("section"),
                        rs.getString("source_field"),
                        rs.getString("entity_type"),
                        rs.getString("raw_text"),
                        rs.getString("hr_reason"),
                        rs.getBigDecimal("confidence")
                ))
                .list();
    }

    private List<EmployeeSummaryRow> loadAvailabilityCandidates(
            ProfileAccessScope.Scope scope,
            String teamId,
            List<String> skillIds
    ) {
        StringBuilder sql = new StringBuilder("""
                SELECT e.id AS employee_id,
                       e.display_name,
                       t.id AS team_id,
                       t.name AS team_name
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
                WHERE 1 = 1
                """);
        List<Object> params = new ArrayList<>();
        appendScopeClause(sql, params, scope, "e.id");

        if (teamId != null) {
            sql.append(" AND COALESCE(cur_om.team_id, e.current_team_id) = ?");
            params.add(teamId);
        }

        // 팀-결정사항 #5: 활성 보유기술 ∪ 개인 수행기술 합집합 기준
        for (String skillId : skillIds) {
            sql.append("""
                     AND (
                         EXISTS (
                             SELECT 1
                             FROM employee_skill es
                             JOIN member_skill_catalog msc ON msc.id = es.member_skill_id
                             WHERE es.employee_id = e.id
                               AND es.is_active = TRUE
                               AND (msc.skill_id = ? OR msc.id = ?)
                         )
                         OR EXISTS (
                             SELECT 1
                             FROM participation p
                             JOIN participation_skill ps ON ps.participation_id = p.id
                             WHERE p.employee_id = e.id
                               AND p.is_active = TRUE
                               AND p.relation_type IN ('DIRECT', 'COLLABORATION')
                               AND ps.relation_type IN ('DIRECT', 'COLLABORATION')
                               AND ps.skill_id = ?
                         )
                     )
                    """);
            params.add(skillId);
            params.add(skillId);
            params.add(skillId);
        }

        sql.append(" ORDER BY e.id ASC");

        return jdbcClient.sql(sql.toString())
                .params(params)
                .query((rs, rowNum) -> new EmployeeSummaryRow(
                        rs.getString("employee_id"),
                        rs.getString("display_name"),
                        rs.getString("team_id"),
                        rs.getString("team_name"),
                        null
                ))
                .list();
    }

    private Map<String, List<AvailabilityParticipationRow>> loadActiveRealParticipations(List<String> employeeIds) {
        if (employeeIds.isEmpty()) {
            return Map.of();
        }
        Map<String, List<AvailabilityParticipationRow>> grouped = new HashMap<>();
        jdbcClient.sql("""
                SELECT p.id AS participation_id,
                       p.employee_id,
                       p.project_id,
                       pr.name AS project_name,
                       p.start_date,
                       p.end_date,
                       p.start_month,
                       p.end_month,
                       p.is_ongoing
                FROM participation p
                JOIN project pr ON pr.id = p.project_id
                WHERE p.is_active = TRUE
                  AND p.relation_type IN ('DIRECT', 'COLLABORATION')
                  AND p.employee_id IN (""" + placeholders(employeeIds.size()) + """
                )
                ORDER BY p.employee_id ASC, p.is_ongoing DESC, p.start_date ASC NULLS LAST, p.id ASC
                """)
                .params(employeeIds)
                .query(rs -> {
                    grouped.computeIfAbsent(rs.getString("employee_id"), ignored -> new ArrayList<>())
                            .add(new AvailabilityParticipationRow(
                                    rs.getString("participation_id"),
                                    rs.getString("project_id"),
                                    rs.getString("project_name"),
                                    toLocalDate(rs.getDate("start_date")),
                                    toLocalDate(rs.getDate("end_date")),
                                    rs.getString("start_month"),
                                    rs.getString("end_month"),
                                    rs.getBoolean("is_ongoing")
                            ));
                });
        return grouped;
    }

    private Set<String> loadEmployeesWithPendingProjectReview(List<String> employeeIds) {
        if (employeeIds.isEmpty()) {
            return Set.of();
        }
        List<String> matched = jdbcClient.sql("""
                SELECT DISTINCT sr.employee_id
                FROM decision_log dl
                JOIN source_row sr ON sr.id = dl.source_row_id
                JOIN profile_file pf ON pf.id = sr.file_id
                WHERE dl.is_latest = TRUE
                  AND dl.status = 'REVIEW_REQUIRED'
                  AND dl.entity_type = 'PROJECT'
                  AND (pf.is_active = TRUE OR pf.status = 'REVIEW_REQUIRED')
                  AND sr.employee_id IN (""" + placeholders(employeeIds.size()) + """
                )
                """)
                .params(employeeIds)
                .query(String.class)
                .list();
        return Set.copyOf(matched);
    }

    private Set<String> loadEmployeesWithActiveConfirmedProfile(List<String> employeeIds) {
        if (employeeIds.isEmpty()) {
            return Set.of();
        }
        List<String> matched = jdbcClient.sql("""
                SELECT DISTINCT pf.employee_id
                FROM profile_file pf
                WHERE pf.is_active = TRUE
                  AND pf.status = 'COMPLETED'
                  AND pf.employee_id IN (""" + placeholders(employeeIds.size()) + """
                )
                """)
                .params(employeeIds)
                .query(String.class)
                .list();
        return Set.copyOf(matched);
    }

    private EmployeeAvailabilityResponse.Item evaluateEmployeeAvailability(
            EmployeeSummaryRow employee,
            List<AvailabilityParticipationRow> participations,
            boolean hasPendingProjectReview,
            boolean hasActiveConfirmedProfile,
            QueryWindow window
    ) {
        List<EmployeeAvailabilityResponse.ConflictParticipation> conflicts = new ArrayList<>();
        boolean hasUnavailable = false;
        boolean hasNeedsConfirmation = false;
        String firstUnavailableMessage = null;
        String firstConfirmationMessage = null;

        for (AvailabilityParticipationRow p : participations) {
            EmployeeAvailabilityResponse.ConflictParticipation evaluated = evaluateParticipation(p, window);
            if (evaluated != null) {
                conflicts.add(evaluated);
                if (evaluated.impact() == AvailabilityStatus.UNAVAILABLE) {
                    hasUnavailable = true;
                    if (firstUnavailableMessage == null) {
                        firstUnavailableMessage = evaluated.message();
                    }
                } else if (evaluated.impact() == AvailabilityStatus.NEEDS_CONFIRMATION) {
                    hasNeedsConfirmation = true;
                    if (firstConfirmationMessage == null) {
                        firstConfirmationMessage = evaluated.message();
                    }
                }
            }
        }

        if (hasUnavailable) {
            return new EmployeeAvailabilityResponse.Item(
                    employee.employeeId(),
                    employee.name(),
                    employee.teamId(),
                    employee.teamName(),
                    AvailabilityStatus.UNAVAILABLE,
                    firstUnavailableMessage,
                    conflicts
            );
        }
        if (hasNeedsConfirmation) {
            return new EmployeeAvailabilityResponse.Item(
                    employee.employeeId(),
                    employee.name(),
                    employee.teamId(),
                    employee.teamName(),
                    AvailabilityStatus.NEEDS_CONFIRMATION,
                    firstConfirmationMessage,
                    conflicts
            );
        }
        if (hasPendingProjectReview) {
            return new EmployeeAvailabilityResponse.Item(
                    employee.employeeId(),
                    employee.name(),
                    employee.teamId(),
                    employee.teamName(),
                    AvailabilityStatus.NEEDS_CONFIRMATION,
                    "검토 대기 중인 프로젝트 일정이 있어 확인이 필요합니다.",
                    List.of()
            );
        }
        if (!hasActiveConfirmedProfile) {
            return new EmployeeAvailabilityResponse.Item(
                    employee.employeeId(),
                    employee.name(),
                    employee.teamId(),
                    employee.teamName(),
                    AvailabilityStatus.NEEDS_CONFIRMATION,
                    "확정된 경력 프로필이 없어 확인이 필요합니다.",
                    List.of()
            );
        }
        return new EmployeeAvailabilityResponse.Item(
                employee.employeeId(),
                employee.name(),
                employee.teamId(),
                employee.teamName(),
                AvailabilityStatus.AVAILABLE,
                "투입 가능",
                List.of()
        );
    }

    private EmployeeAvailabilityResponse.ConflictParticipation evaluateParticipation(
            AvailabilityParticipationRow p,
            QueryWindow window
    ) {
        YearMonth startYm = p.startDate() == null && p.startMonth() != null ? YearMonth.parse(p.startMonth()) : null;
        YearMonth endYm = !p.isOngoing() && p.endDate() == null && p.endMonth() != null
                ? YearMonth.parse(p.endMonth())
                : null;

        LocalDate startMin = p.startDate() != null ? p.startDate() : (startYm != null ? startYm.atDay(1) : null);
        LocalDate endMax = p.isOngoing()
                ? LocalDate.MAX
                : (p.endDate() != null ? p.endDate() : (endYm != null ? endYm.atEndOfMonth() : null));

        // 1. 확실히 겹치지 않는 경우 제외
        if (endMax != null && endMax.isBefore(window.startDate())) {
            return null;
        }
        if (startMin != null && startMin.isAfter(window.endDate())) {
            return null;
        }

        // 2. 월 단위 종료일이 요청 시작 월과 맞물리는 경우: 임의 말일 보정 대신 확인 필요 반환 (팀-결정사항 #2)
        if (endYm != null && endYm.equals(window.startMonth())) {
            String msg = endYm.getMonthValue() + "월 종료 예정(정확한 일자 확인 필요)";
            return toConflict(p, AvailabilityStatus.NEEDS_CONFIRMATION, msg);
        }

        // 3. 월 단위 시작일이 요청 종료 월과 맞물리는 경우
        if (startYm != null && startYm.equals(window.endMonth())) {
            String msg = startYm.getMonthValue() + "월 시작 예정(정확한 일자 확인 필요)";
            return toConflict(p, AvailabilityStatus.NEEDS_CONFIRMATION, msg);
        }

        // 4. 시작일 또는 비진행 종료일이 모두 비어 있어 일정 확정이 불가능한 경우
        if (startMin == null || endMax == null) {
            return toConflict(p, AvailabilityStatus.NEEDS_CONFIRMATION, "참여 기간 정보 부족(정확한 일자 확인 필요)");
        }

        // 5. 그 외에는 요청 기간과 확실히 겹침
        String msg = p.isOngoing()
                ? "진행 중 프로젝트 일정과 겹칩니다."
                : "기존 프로젝트 참여 일정과 겹칩니다.";
        return toConflict(p, AvailabilityStatus.UNAVAILABLE, msg);
    }

    private static EmployeeAvailabilityResponse.ConflictParticipation toConflict(
            AvailabilityParticipationRow p,
            AvailabilityStatus impact,
            String message
    ) {
        return new EmployeeAvailabilityResponse.ConflictParticipation(
                p.participationId(),
                p.projectId(),
                p.projectName(),
                p.startDate(),
                p.endDate(),
                p.startMonth(),
                p.endMonth(),
                p.isOngoing(),
                impact,
                message
        );
    }

    private static QueryWindow parseQueryWindow(
            String startDateRaw,
            String endDateRaw,
            String startMonthRaw,
            String endMonthRaw
    ) {
        String sd = trimToNull(startDateRaw);
        String ed = trimToNull(endDateRaw);
        String sm = trimToNull(startMonthRaw);
        String em = trimToNull(endMonthRaw);

        boolean hasDate = sd != null || ed != null;
        boolean hasMonth = sm != null || em != null;

        if (hasDate && hasMonth) {
            throw ProfileFileException.badRequest(
                    "CLIENT_VALIDATION_ERROR",
                    "startDate/endDate와 startMonth/endMonth는 동시에 지정할 수 없습니다."
            );
        }
        if (!hasDate && !hasMonth) {
            throw ProfileFileException.badRequest(
                    "CLIENT_VALIDATION_ERROR",
                    "조회 기간(startDate/endDate 또는 startMonth/endMonth)은 필수입니다."
            );
        }

        if (hasDate) {
            if (sd == null || ed == null) {
                throw ProfileFileException.badRequest(
                        "CLIENT_VALIDATION_ERROR",
                        "startDate와 endDate를 모두 입력해 주세요."
                );
            }
            LocalDate start = parseLocalDate(sd, "startDate");
            LocalDate end = parseLocalDate(ed, "endDate");
            if (end.isBefore(start)) {
                throw ProfileFileException.badRequest(
                        "CLIENT_VALIDATION_ERROR",
                        "endDate는 startDate보다 빠를 수 없습니다."
                );
            }
            return new QueryWindow(start, end, YearMonth.from(start), YearMonth.from(end));
        }

        if (sm == null || em == null) {
            throw ProfileFileException.badRequest(
                    "CLIENT_VALIDATION_ERROR",
                    "startMonth와 endMonth를 모두 입력해 주세요."
            );
        }
        YearMonth startMonth = parseYearMonth(sm, "startMonth");
        YearMonth endMonth = parseYearMonth(em, "endMonth");
        if (endMonth.isBefore(startMonth)) {
            throw ProfileFileException.badRequest(
                    "CLIENT_VALIDATION_ERROR",
                    "endMonth는 startMonth보다 빠를 수 없습니다."
            );
        }
        return new QueryWindow(startMonth.atDay(1), endMonth.atEndOfMonth(), startMonth, endMonth);
    }

    private static LocalDate parseLocalDate(String value, String fieldName) {
        try {
            return LocalDate.parse(value);
        } catch (DateTimeParseException e) {
            throw ProfileFileException.badRequest(
                    "CLIENT_VALIDATION_ERROR",
                    fieldName + "는 YYYY-MM-DD 형식이어야 합니다: " + value
            );
        }
    }

    private static YearMonth parseYearMonth(String value, String fieldName) {
        try {
            return YearMonth.parse(value);
        } catch (DateTimeParseException e) {
            throw ProfileFileException.badRequest(
                    "CLIENT_VALIDATION_ERROR",
                    fieldName + "는 YYYY-MM 형식이어야 합니다: " + value
            );
        }
    }

    private static AvailabilityStatus parseAvailabilityStatus(String raw) {
        String trimmed = trimToNull(raw);
        if (trimmed == null) {
            return null;
        }
        try {
            return AvailabilityStatus.valueOf(trimmed.toUpperCase());
        } catch (IllegalArgumentException e) {
            throw ProfileFileException.badRequest(
                    "CLIENT_VALIDATION_ERROR",
                    "유효하지 않은 status 값입니다: " + raw + " (AVAILABLE, UNAVAILABLE, NEEDS_CONFIRMATION 중 선택)"
            );
        }
    }

    private static List<String> normalizeSkillIds(List<String> skillIds) {
        if (skillIds == null || skillIds.isEmpty()) {
            return List.of();
        }
        LinkedHashSet<String> result = new LinkedHashSet<>();
        for (String raw : skillIds) {
            if (raw == null) {
                continue;
            }
            for (String part : raw.split(",")) {
                String trimmed = trimToNull(part);
                if (trimmed != null) {
                    result.add(trimmed);
                }
            }
        }
        return List.copyOf(result);
    }

    private static void appendScopeClause(
            StringBuilder sql,
            List<Object> params,
            ProfileAccessScope.Scope scope,
            String column
    ) {
        if (scope.unrestricted()) {
            return;
        }
        List<String> allowed = List.copyOf(scope.employeeIds());
        sql.append(" AND ").append(column).append(" IN (").append(placeholders(allowed.size())).append(")");
        params.addAll(allowed);
    }

    private static void validatePagination(int page, int size) {
        if (page < 0) {
            throw ProfileFileException.badRequest("CLIENT_VALIDATION_ERROR", "page는 0 이상이어야 합니다.");
        }
        if (size < 1 || size > MAX_PAGE_SIZE) {
            throw ProfileFileException.badRequest(
                    "CLIENT_VALIDATION_ERROR",
                    "size는 1 이상 " + MAX_PAGE_SIZE + " 이하여야 합니다."
            );
        }
    }

    private static String placeholders(int count) {
        return String.join(", ", Collections.nCopies(count, "?"));
    }

    private static String trimToNull(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    private static LocalDate toLocalDate(Date sqlDate) {
        return sqlDate == null ? null : sqlDate.toLocalDate();
    }

    private record QueryWindow(LocalDate startDate, LocalDate endDate, YearMonth startMonth, YearMonth endMonth) {
    }

    private record EmployeeSummaryRow(
            String employeeId,
            String name,
            String teamId,
            String teamName,
            BigDecimal totalYears,
            BigDecimal tenureYears,
            boolean hasCareer
    ) {
        private EmployeeSummaryRow(
                String employeeId,
                String name,
                String teamId,
                String teamName,
                BigDecimal totalYears
        ) {
            this(employeeId, name, teamId, teamName, totalYears, null, totalYears != null);
        }
    }

    private record ParticipationHeaderRow(
            String participationId,
            String projectId,
            String projectName,
            String businessType,
            LocalDate startDate,
            LocalDate endDate,
            String startMonth,
            String endMonth,
            boolean isOngoing,
            String relationType,
            String achievement,
            String sourceRowId,
            String decisionId
    ) {
    }

    private record AvailabilityParticipationRow(
            String participationId,
            String projectId,
            String projectName,
            LocalDate startDate,
            LocalDate endDate,
            String startMonth,
            String endMonth,
            boolean isOngoing
    ) {
    }
}
