package com.jevra.server.review;

import com.jevra.server.graph.CareerGraph;
import com.jevra.server.graph.CareerGraph.Client;
import com.jevra.server.graph.CareerGraph.Employee;
import com.jevra.server.graph.CareerGraph.FactSource;
import com.jevra.server.graph.CareerGraph.Participation;
import com.jevra.server.graph.CareerGraph.Project;
import com.jevra.server.graph.CareerGraph.Skill;
import com.jevra.server.graph.CareerGraph.SkillLink;
import com.jevra.server.graph.CareerGraph.SkillOrigin;
import com.jevra.server.graph.CareerGraph.SkillsetLevel;
import java.math.BigDecimal;
import java.sql.Date;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/**
 * PostgreSQL 확정 경력 테이블({@code is_active = true})을 읽어
 * #56 {@link com.jevra.server.graph.GraphSyncService}가 적재하는 {@link CareerGraph}를 조립한다.
 *
 * <p>확정 테이블의 활성 행만 조회하므로 검토 대기({@code REVIEW_REQUIRED})·제외({@code EXCLUDED}) 항목은
 * 그래프에 절대 포함되지 않는다.
 */
@Component
public class ConfirmedCareerGraphBuilder {

    private final JdbcClient jdbcClient;

    public ConfirmedCareerGraphBuilder(JdbcClient jdbcClient) {
        this.jdbcClient = jdbcClient;
    }

    public Optional<CareerGraph> buildForEmployee(String employeeId) {
        Optional<EmployeeBasic> basicOpt = jdbcClient.sql("""
                SELECT e.id, e.display_name, pc.total_years
                FROM employee e
                LEFT JOIN profile_career pc ON pc.employee_id = e.id
                WHERE e.id = ?
                """)
                .param(employeeId)
                .query((rs, rowNum) -> new EmployeeBasic(
                        rs.getString("id"),
                        rs.getString("display_name"),
                        toDouble(rs.getBigDecimal("total_years"))
                ))
                .optional();
        if (basicOpt.isEmpty()) {
            return Optional.empty();
        }
        EmployeeBasic basic = basicOpt.get();

        // 직무·직무등급·스킬셋 (활성 확정 행만)
        List<JobSkillsetRow> jobRows = jdbcClient.sql("""
                SELECT ss.job_id, ejs.job_grade_id, ejs.skillset_id, ejs.level, ejs.career_months
                FROM employee_job_skillset ejs
                JOIN skillset ss ON ss.id = ejs.skillset_id
                WHERE ejs.employee_id = ?
                  AND ejs.is_active = TRUE
                """)
                .param(employeeId)
                .query((rs, rowNum) -> new JobSkillsetRow(
                        rs.getString("job_id"),
                        rs.getString("job_grade_id"),
                        rs.getString("skillset_id"),
                        rs.getInt("level"),
                        (Integer) rs.getObject("career_months")
                ))
                .list();

        List<String> jobIds = jobRows.stream().map(JobSkillsetRow::jobId).distinct().sorted().toList();
        List<String> jobGradeIds = jobRows.stream().map(JobSkillsetRow::jobGradeId).distinct().sorted().toList();
        List<String> skillsetIds = jobRows.stream().map(JobSkillsetRow::skillsetId).distinct().sorted().toList();

        // 같은 스킬셋이 여러 행이면 숙련도가 높은 행, 같으면 직무 경력이 긴 행을 쓴다.
        Map<String, SkillsetLevel> skillsetLevels = new LinkedHashMap<>();
        for (JobSkillsetRow row : jobRows) {
            skillsetLevels.merge(row.skillsetId(), new SkillsetLevel(row.skillsetId(), row.jobId(), row.level(),
                    row.careerMonths(), row.jobGradeId()), SkillsetLevel::stronger);
        }

        // 자격증 (활성 확정 행만)
        List<String> certificationIds = jdbcClient.sql("""
                SELECT DISTINCT certification_id
                FROM employee_certification
                WHERE employee_id = ?
                  AND is_active = TRUE
                ORDER BY certification_id ASC
                """)
                .param(employeeId)
                .query(String.class)
                .list();

        // 지금 팀: 현재 소속 이력, 없으면 직원의 현재 팀
        List<String> teamIds = jdbcClient.sql("""
                SELECT team_id
                FROM organization_membership
                WHERE employee_id = ?
                  AND is_current = TRUE
                  AND is_active = TRUE
                UNION
                SELECT current_team_id
                FROM employee
                WHERE id = ?
                  AND current_team_id IS NOT NULL
                  AND NOT EXISTS (
                      SELECT 1 FROM organization_membership
                      WHERE employee_id = ? AND is_current = TRUE AND is_active = TRUE)
                """)
                .params(employeeId, employeeId, employeeId)
                .query(String.class)
                .list();

        Employee employee = new Employee(
                basic.employeeId(),
                basic.name(),
                basic.careerYears(),
                jobIds,
                jobGradeIds,
                skillsetIds,
                List.copyOf(skillsetLevels.values()),
                certificationIds,
                teamIds
        );

        // 참여 이력 (p.is_active = true 강제, 역할·기술 자식 상속)
        List<ParticipationRow> partRows = jdbcClient.sql("""
                SELECT p.id AS participation_id,
                       p.source_row_id,
                       p.start_date,
                       p.end_date,
                       p.start_month,
                       p.end_month,
                       p.is_ongoing,
                       pr.id AS project_id,
                       pr.name AS project_name,
                       pr.business_type,
                       pr.project_year,
                       pr.is_internal,
                       dl.status AS decision_status,
                       dl.confidence
                FROM participation p
                JOIN project pr ON pr.id = p.project_id
                JOIN decision_log dl ON dl.id = p.decision_id
                WHERE p.employee_id = ?
                  AND p.is_active = TRUE
                ORDER BY p.id ASC
                """)
                .param(employeeId)
                .query((rs, rowNum) -> new ParticipationRow(
                        rs.getString("participation_id"),
                        rs.getString("source_row_id"),
                        toLocalDate(rs.getDate("start_date")),
                        toLocalDate(rs.getDate("end_date")),
                        rs.getString("start_month"),
                        rs.getString("end_month"),
                        rs.getBoolean("is_ongoing"),
                        rs.getString("project_id"),
                        rs.getString("project_name"),
                        rs.getString("business_type"),
                        rs.getInt("project_year"),
                        rs.getBoolean("is_internal"),
                        toFactSource(rs.getString("decision_status")),
                        toDouble(rs.getBigDecimal("confidence"))
                ))
                .list();

        List<Participation> participations = new ArrayList<>();
        Map<String, SkillAccumulator> projectSkills = new LinkedHashMap<>();

        // 동일 (project_id, source_row_id) 중복 방지
        Set<String> seenParticipationKeys = new LinkedHashSet<>();
        for (ParticipationRow row : partRows) {
            String dedupKey = row.projectId() + "::" + row.sourceRowId();
            if (!seenParticipationKeys.add(dedupKey)) {
                continue;
            }
            List<String> roleIds = jdbcClient.sql("""
                    SELECT role_id
                    FROM participation_role
                    WHERE participation_id = ?
                    ORDER BY role_id ASC
                    """)
                    .param(row.participationId())
                    .query(String.class)
                    .list();

            List<ParticipationSkillRow> pSkills = jdbcClient.sql("""
                    SELECT ps.skill_id, s.name, s.kind, ps.confidence, dl.status AS decision_status
                    FROM participation_skill ps
                    JOIN skill s ON s.id = ps.skill_id
                    LEFT JOIN decision_log dl ON dl.id = ps.decision_id
                    WHERE ps.participation_id = ?
                    ORDER BY ps.skill_id ASC
                    """)
                    .param(row.participationId())
                    .query((rs, rowNum) -> new ParticipationSkillRow(
                            rs.getString("skill_id"),
                            rs.getString("name"),
                            rs.getString("kind"),
                            toDouble(rs.getBigDecimal("confidence")),
                            toFactSource(rs.getString("decision_status"))
                    ))
                    .list();

            List<String> domainIds = jdbcClient.sql("""
                    SELECT DISTINCT domain_id
                    FROM project_domain
                    WHERE project_id = ?
                      AND is_active = TRUE
                    ORDER BY domain_id ASC
                    """)
                    .param(row.projectId())
                    .query(String.class)
                    .list();

            List<Client> clients = row.internal() ? List.of() : jdbcClient.sql("""
                    SELECT DISTINCT c.id, c.name, c.group_name
                    FROM project_client pc
                    JOIN client c ON c.id = pc.client_id
                    WHERE pc.project_id = ?
                      AND pc.is_active = TRUE
                      AND pc.relationship_kind = 'FINAL_CUSTOMER'
                    ORDER BY c.id ASC
                    """)
                    .param(row.projectId())
                    .query((rs, rowNum) -> new Client(
                            rs.getString("id"),
                            rs.getString("name"),
                            rs.getString("group_name")
                    ))
                    .list();

            Project project = new Project(
                    row.projectId(),
                    row.projectName(),
                    row.businessType(),
                    row.projectYear(),
                    row.internal(),
                    domainIds,
                    clients
            );

            LocalDate startDate = row.startDate();
            if (startDate == null && row.startMonth() != null) {
                startDate = YearMonth.parse(row.startMonth()).atDay(1);
            }
            LocalDate endDate = row.ongoing() ? null : row.endDate();
            if (!row.ongoing() && endDate == null && row.endMonth() != null) {
                endDate = YearMonth.parse(row.endMonth()).atEndOfMonth();
            }
            if (startDate != null && endDate != null && endDate.isBefore(startDate)) {
                endDate = null;
            }

            participations.add(new Participation(
                    project,
                    row.sourceRowId(),
                    roleIds,
                    pSkills.stream().map(ParticipationSkillRow::skillId).distinct().toList(),
                    startDate,
                    endDate,
                    row.ongoing(),
                    null,
                    row.source(),
                    row.confidence()
            ));

            for (ParticipationSkillRow ps : pSkills) {
                projectSkills.computeIfAbsent(
                        ps.skillId(),
                        ignored -> new SkillAccumulator(
                                new Skill(ps.skillId(), ps.name(), ps.kind()),
                                SkillOrigin.PROJECT,
                                ps.source(),
                                ps.confidence()
                        )
                ).addSourceRow(row.sourceRowId(), ps.source(), ps.confidence());
            }
        }

        // 보유기술 표(MS###) + 프로젝트 수행기술(S###) 합치기
        List<SkillLink> skillLinks = new ArrayList<>();
        for (SkillAccumulator acc : projectSkills.values()) {
            skillLinks.add(acc.toSkillLink());
        }

        List<EmployeeSkillRow> profileSkills = jdbcClient.sql("""
                SELECT es.member_skill_id,
                       es.proficiency,
                       msc.skill_name,
                       tc.category,
                       COALESCE(dl.source_row_id, es.source_file_id, es.employee_id) AS source_row_ref,
                       dl.status AS decision_status,
                       dl.confidence
                FROM employee_skill es
                JOIN member_skill_catalog msc ON msc.id = es.member_skill_id
                JOIN tech_category tc ON tc.id = msc.tech_category_id
                LEFT JOIN decision_log dl ON dl.id = es.decision_id
                WHERE es.employee_id = ?
                  AND es.is_active = TRUE
                ORDER BY es.member_skill_id ASC
                """)
                .param(employeeId)
                .query((rs, rowNum) -> new EmployeeSkillRow(
                        rs.getString("member_skill_id"),
                        rs.getString("proficiency"),
                        rs.getString("skill_name"),
                        rs.getString("category"),
                        rs.getString("source_row_ref"),
                        toFactSource(rs.getString("decision_status")),
                        toDouble(rs.getBigDecimal("confidence"))
                ))
                .list();

        for (EmployeeSkillRow ps : profileSkills) {
            skillLinks.add(new SkillLink(
                    new Skill(ps.memberSkillId(), ps.skillName(), ps.category()),
                    SkillOrigin.PROFILE,
                    List.of(ps.sourceRowRef()),
                    ps.source(),
                    ps.confidence(),
                    CareerGraph.proficiency(ps.proficiency())
            ));
        }

        return Optional.of(new CareerGraph(employee, participations, skillLinks));
    }

    private static FactSource toFactSource(String decisionStatus) {
        if ("HR_CONFIRMED".equals(decisionStatus)) {
            return FactSource.HR_CONFIRMED;
        }
        return FactSource.JEV;
    }

    private static LocalDate toLocalDate(Date date) {
        return date == null ? null : date.toLocalDate();
    }

    private static Double toDouble(BigDecimal value) {
        return value == null ? null : value.doubleValue();
    }

    private record EmployeeBasic(String employeeId, String name, Double careerYears) {
    }

    private record JobSkillsetRow(String jobId, String jobGradeId, String skillsetId, int level,
                                  Integer careerMonths) {
    }

    private record ParticipationRow(
            String participationId,
            String sourceRowId,
            LocalDate startDate,
            LocalDate endDate,
            String startMonth,
            String endMonth,
            boolean ongoing,
            String projectId,
            String projectName,
            String businessType,
            int projectYear,
            boolean internal,
            FactSource source,
            Double confidence
    ) {
    }

    private record ParticipationSkillRow(
            String skillId,
            String name,
            String kind,
            Double confidence,
            FactSource source
    ) {
    }

    private record EmployeeSkillRow(
            String memberSkillId,
            String proficiency,
            String skillName,
            String category,
            String sourceRowRef,
            FactSource source,
            Double confidence
    ) {
    }

    private static final class SkillAccumulator {
        private final Skill skill;
        private final SkillOrigin origin;
        private final Set<String> sourceRowIds = new LinkedHashSet<>();
        private FactSource source;
        private Double confidence;

        private SkillAccumulator(Skill skill, SkillOrigin origin, FactSource source, Double confidence) {
            this.skill = skill;
            this.origin = origin;
            this.source = source;
            this.confidence = confidence;
        }

        void addSourceRow(String sourceRowId, FactSource nextSource, Double nextConfidence) {
            sourceRowIds.add(sourceRowId);
            if (nextSource == FactSource.HR_CONFIRMED) {
                this.source = FactSource.HR_CONFIRMED;
            }
            if (nextConfidence != null && (this.confidence == null || nextConfidence > this.confidence)) {
                this.confidence = nextConfidence;
            }
        }

        SkillLink toSkillLink() {
            return new SkillLink(
                    skill,
                    origin,
                    sourceRowIds.stream().sorted().toList(),
                    source,
                    confidence
            );
        }
    }
}
