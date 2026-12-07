package com.jevra.server.review;

import com.jevra.server.profile.DecisionStatus;
import com.jevra.server.standard.StandardEntityType;
import com.jevra.server.standard.StandardEntityValidator;
import java.math.BigDecimal;
import java.sql.Date;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;

/**
 * 파일 내 모든 검토 대기({@code REVIEW_REQUIRED}) 건이 해소된 시점에
 * 확정 판정({@code AUTO_CONFIRMED}, {@code HR_CONFIRMED})만 확정 경력 테이블
 * ({@code profile_career}, {@code employee_job_skillset}, {@code participation},
 * {@code participation_role}, {@code participation_skill}, {@code employee_skill},
 * {@code employee_certification}, {@code organization_membership}, {@code employee_assignment_item},
 * {@code core_competency}, {@code expert_activity}, {@code award})에 투영하고
 * {@code profile_file.status = COMPLETED} 및 활성 파일 전환을 수행하는 프로젝터 (#65, JEV-135).
 *
 * <p>반드시 호출자의 PostgreSQL 트랜잭션 내에서 호출되어야 한다.
 * {@code REVIEW_REQUIRED}·{@code EXCLUDED} 판정은 확정 테이블에 절대 반영하지 않으며,
 * 공식 프로젝트 관계({@code project_client}, {@code project_domain}, {@code project_skill})는
 * 재업로드·재투영 시에도 철회하지 않고 보존한다.
 */
@Component
public class ConfirmedCareerProjector {

    private static final ZoneId SEOUL_ZONE = ZoneId.of("Asia/Seoul");
    private static final TypeReference<Map<String, Object>> MAP_TYPE = new TypeReference<>() {};
    private static final Pattern FULL_DATE_PATTERN = Pattern.compile("(\\d{4})[.\\-/](\\d{1,2})[.\\-/](\\d{1,2})");
    private static final Pattern COMPACT_DATE_PATTERN = Pattern.compile("(?<!\\d)(\\d{4})(\\d{2})(\\d{2})(?!\\d)");
    private static final Pattern YEAR_MONTH_PATTERN = Pattern.compile("(\\d{4})[.\\-/](\\d{1,2})");
    private static final Pattern COMPACT_YEAR_MONTH_PATTERN = Pattern.compile("(?<!\\d)(\\d{4})(\\d{2})(?!\\d)");
    private static final Pattern NUMBER_PATTERN = Pattern.compile("(\\d+(?:\\.\\d+)?)");
    private static final Pattern KOREAN_YEARS_PATTERN = Pattern.compile("(\\d+(?:\\.\\d+)?)\\s*년");
    private static final Pattern KOREAN_MONTHS_PATTERN = Pattern.compile("(\\d+)\\s*개월");
    private static final DateTimeFormatter YM_FMT = DateTimeFormatter.ofPattern("yyyy-MM");

    private final JdbcClient jdbcClient;
    private final StandardEntityValidator standardValidator;
    private final ObjectMapper objectMapper;

    public ConfirmedCareerProjector(
            JdbcClient jdbcClient,
            StandardEntityValidator standardValidator,
            ObjectMapper objectMapper
    ) {
        this.jdbcClient = jdbcClient;
        this.standardValidator = standardValidator;
        this.objectMapper = objectMapper;
    }

    /**
     * 파일에 남은 {@code REVIEW_REQUIRED} 최신 판정이 0건이면 확정 경력 테이블을 갱신하고
     * 파일을 {@code COMPLETED}로 전환한다.
     *
     * @return 완료 전환이 수행되었으면 커밋 후 훅 실행에 필요한 이벤트, 아직 검토 대기 건이 남아 있으면 빈 값
     */
    public Optional<ConfirmedCareerHook.ConfirmedCareerEvent> projectAndCompleteIfReady(String fileId) {
        long remaining = countRemainingReviewRequired(fileId);
        if (remaining > 0) {
            return Optional.empty();
        }

        Optional<FileMeta> fileMetaOpt = findFileMeta(fileId);
        if (fileMetaOpt.isEmpty()) {
            return Optional.empty();
        }
        FileMeta file = fileMetaOpt.get();

        // 동일 직원의 활성 파일 전환·확정 경력 재투영 경합을 직렬화한다.
        jdbcClient.sql("SELECT id FROM employee WHERE id = ? FOR UPDATE")
                .param(file.employeeId())
                .query(String.class)
                .optional();

        boolean newerActiveExists = Boolean.TRUE.equals(jdbcClient.sql("""
                SELECT EXISTS (
                    SELECT 1
                    FROM profile_file
                    WHERE employee_id = ?
                      AND is_active = TRUE
                      AND version > ?
                )
                """)
                .params(file.employeeId(), file.version())
                .query(Boolean.class)
                .single());

        // 더 최신 활성 파일이 없는 경우에만 이 파일을 활성 파일로 전환하고 확정 경력 테이블을 갱신한다.
        if (!newerActiveExists) {
            projectConfirmedFacts(file);
            jdbcClient.sql("""
                    UPDATE profile_file
                    SET is_active = FALSE
                    WHERE employee_id = ?
                      AND is_active = TRUE
                      AND id <> ?
                    """)
                    .params(file.employeeId(), file.fileId())
                    .update();
            jdbcClient.sql("""
                    UPDATE profile_file
                    SET status = 'COMPLETED',
                        is_active = TRUE
                    WHERE id = ?
                    """)
                    .param(file.fileId())
                    .update();
        } else {
            jdbcClient.sql("""
                    UPDATE profile_file
                    SET status = 'COMPLETED'
                    WHERE id = ?
                    """)
                    .param(file.fileId())
                    .update();
            return Optional.empty();
        }

        LatestJobRef jobRef = markLatestJobGraphSyncPending(file.fileId());
        return Optional.of(new ConfirmedCareerHook.ConfirmedCareerEvent(
                file.fileId(),
                file.employeeId(),
                jobRef == null ? null : jobRef.jobId(),
                jobRef == null ? 1 : jobRef.targetRevision()
        ));
    }

    public long countRemainingReviewRequired(String fileId) {
        Long count = jdbcClient.sql("""
                SELECT COUNT(*)
                FROM decision_log dl
                JOIN source_row sr ON sr.id = dl.source_row_id
                WHERE sr.file_id = ?
                  AND dl.is_latest = TRUE
                  AND dl.status = 'REVIEW_REQUIRED'
                """)
                .param(fileId)
                .query(Long.class)
                .single();
        return count == null ? 0L : count;
    }

    private void projectConfirmedFacts(FileMeta file) {
        String employeeId = file.employeeId();
        String fileId = file.fileId();

        // 1) 이전 파일 출처의 확정 사실 비활성화 (공식 프로젝트 관계 project_client/domain/skill은 보존)
        deactivatePreviousEmployeeFacts(employeeId);

        List<SourceRowData> rows = loadSourceRows(fileId);
        List<ConfirmedDecision> confirmedDecisions = loadConfirmedDecisions(fileId);

        Map<String, List<ConfirmedDecision>> decisionsByRow = new HashMap<>();
        for (ConfirmedDecision d : confirmedDecisions) {
            decisionsByRow.computeIfAbsent(d.sourceRowId(), ignored -> new ArrayList<>()).add(d);
        }

        // 파일 전체에서 확정된 대표 JOB_GRADE (행 단위 누락 시 폴백용)
        String fallbackJobGradeId = confirmedDecisions.stream()
                .filter(d -> d.entityType() == StandardEntityType.JOB_GRADE)
                .filter(d -> standardValidator.exists(StandardEntityType.JOB_GRADE, d.standardId()))
                .map(ConfirmedDecision::standardId)
                .findFirst()
                .orElse(null);

        LocalDate today = LocalDate.now(SEOUL_ZONE);

        for (SourceRowData row : rows) {
            List<ConfirmedDecision> rowDecisions = decisionsByRow.getOrDefault(row.sourceRowId(), List.of());
            String section = row.section() == null ? "" : row.section().trim().toLowerCase(Locale.ROOT);
            String subsection = row.subsection() == null ? "" : row.subsection().trim().toLowerCase(Locale.ROOT);
            String sectionScope = subsection.isEmpty() ? section : section + " " + subsection;
            Map<String, Object> cells = row.cells();

            // 2) profile_career
            if (section.contains("career") || section.equals("profile") || section.equals("프로필") || section.contains("경력")) {
                BigDecimal totalYears = parseDecimal(cells, "total_years", "totalYears", "총경력", "총 경력", "전체경력", "전체 경력");
                BigDecimal tenureYears = parseDecimal(cells, "tenure_years", "tenureYears", "근속연수", "근속 연수");
                if (totalYears != null || tenureYears != null) {
                    upsertProfileCareer(employeeId, totalYears, tenureYears, row.sourceRowId(), fileId);
                }
            }

            // 3) participation + participation_role + participation_skill
            Map<String, ConfirmedDecision> projectDecisions = strongestByStandardId(
                    rowDecisions, StandardEntityType.PROJECT
            );
            for (ConfirmedDecision projectDecision : projectDecisions.values()) {
                if (!standardValidator.exists(StandardEntityType.PROJECT, projectDecision.standardId())) {
                    continue;
                }
                String participationId = newId("part");
                PeriodInfo period = parsePeriod(cells);
                String achievement = firstText(cells, "achievement", "주요성과", "성과", "주요업무");
                jdbcClient.sql("""
                        INSERT INTO participation (
                            id, employee_id, project_id, start_date, end_date,
                            start_month, end_month, is_ongoing, relation_type,
                            achievement, source_row_id, decision_id, source_file_id, is_active
                        )
                        VALUES (?, ?, ?, ?, ?, ?, ?, ?, 'DIRECT', ?, ?, ?, ?, TRUE)
                        """)
                        .params(
                                participationId,
                                employeeId,
                                projectDecision.standardId(),
                                toSqlDate(period.startDate()),
                                toSqlDate(period.endDate()),
                                period.startMonth(),
                                period.endMonth(),
                                period.ongoing(),
                                achievement,
                                row.sourceRowId(),
                                projectDecision.decisionId(),
                                fileId
                        )
                        .update();

                for (ConfirmedDecision roleDecision : strongestByStandardId(rowDecisions, StandardEntityType.ROLE).values()) {
                    if (!standardValidator.exists(StandardEntityType.ROLE, roleDecision.standardId())) {
                        continue;
                    }
                    jdbcClient.sql("""
                            INSERT INTO participation_role (id, participation_id, role_id, relation_type, decision_id)
                            VALUES (?, ?, ?, 'DIRECT', ?)
                            ON CONFLICT (participation_id, role_id) DO NOTHING
                            """)
                            .params(newId("prole"), participationId, roleDecision.standardId(), roleDecision.decisionId())
                            .update();
                }

                for (ConfirmedDecision skillDecision : strongestByStandardId(rowDecisions, StandardEntityType.SKILL).values()) {
                    if (!standardValidator.exists(StandardEntityType.SKILL, skillDecision.standardId())) {
                        continue;
                    }
                    jdbcClient.sql("""
                            INSERT INTO participation_skill (
                                id, participation_id, skill_id, relation_type,
                                evidence_text, confidence, decision_id
                            )
                            VALUES (?, ?, ?, 'DIRECT', ?, ?, ?)
                            ON CONFLICT (participation_id, skill_id) DO NOTHING
                            """)
                            .params(
                                    newId("pskill"),
                                    participationId,
                                    skillDecision.standardId(),
                                    skillDecision.evidenceSentence(),
                                    skillDecision.confidence(),
                                    skillDecision.decisionId()
                            )
                            .update();
                }
            }

            // 4) employee_job_skillset
            Map<String, ConfirmedDecision> skillsetDecisions = strongestByStandardId(
                    rowDecisions, StandardEntityType.SKILLSET
            );
            String rowJobGradeId = strongestByStandardId(rowDecisions, StandardEntityType.JOB_GRADE).values().stream()
                    .map(ConfirmedDecision::standardId)
                    .filter(id -> standardValidator.exists(StandardEntityType.JOB_GRADE, id))
                    .findFirst()
                    .orElse(fallbackJobGradeId);

            if (!skillsetDecisions.isEmpty() && rowJobGradeId != null) {
                int level = parseLevel(cells);
                Integer careerMonths = parseCareerMonths(cells);
                LocalDate grantedDate = parseDate(firstText(
                        cells, "granted_date", "grantedDate", "부여일", "스킬셋 부여일", "스킬셋부여일"
                ));
                String description = firstText(cells, "description", "설명");
                String levelReason = firstText(cells, "level_reason", "levelReason", "레벨사유", "레벨 사유");
                String sourceKind = resolveJobSourceKind(section);

                for (ConfirmedDecision ssDecision : skillsetDecisions.values()) {
                    if (!standardValidator.exists(StandardEntityType.SKILLSET, ssDecision.standardId())) {
                        continue;
                    }
                    Map<String, Object> evidence = new LinkedHashMap<>();
                    evidence.put("sourceRowId", row.sourceRowId());
                    evidence.put("skillsetDecisionId", ssDecision.decisionId());
                    evidence.put("jobGradeId", rowJobGradeId);

                    jdbcClient.sql("""
                            INSERT INTO employee_job_skillset (
                                id, employee_id, job_grade_id, skillset_id, source_kind,
                                level, career_months, granted_date, description, level_reason,
                                evidence, source_row_id, decision_id, source_file_id, is_active
                            )
                            VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?::jsonb, ?, ?, ?, TRUE)
                            """)
                            .params(
                                    newId("ejs"),
                                    employeeId,
                                    rowJobGradeId,
                                    ssDecision.standardId(),
                                    sourceKind,
                                    level,
                                    careerMonths,
                                    toSqlDate(grantedDate),
                                    description,
                                    levelReason,
                                    writeJson(evidence),
                                    row.sourceRowId(),
                                    ssDecision.decisionId(),
                                    fileId
                            )
                            .update();
                }
            }

            // 5) employee_skill (MEMBER_SKILL: MS###)
            for (ConfirmedDecision msDecision : strongestByStandardId(rowDecisions, StandardEntityType.MEMBER_SKILL).values()) {
                if (!standardValidator.exists(StandardEntityType.MEMBER_SKILL, msDecision.standardId())) {
                    continue;
                }
                String proficiency = parseProficiency(firstText(cells, "proficiency", "숙련도", "수준"));
                Map<String, Object> evidence = new LinkedHashMap<>();
                evidence.put("sourceRowId", row.sourceRowId());
                evidence.put("decisionId", msDecision.decisionId());
                evidence.put("rawText", msDecision.rawText());

                jdbcClient.sql("""
                        INSERT INTO employee_skill (
                            employee_id, member_skill_id, proficiency, evidence,
                            decision_id, source_file_id, is_active
                        )
                        VALUES (?, ?, ?, ?::jsonb, ?, ?, TRUE)
                        ON CONFLICT (employee_id, member_skill_id) DO UPDATE
                        SET proficiency = EXCLUDED.proficiency,
                            evidence = EXCLUDED.evidence,
                            decision_id = EXCLUDED.decision_id,
                            source_file_id = EXCLUDED.source_file_id,
                            is_active = TRUE
                        """)
                        .params(
                                employeeId,
                                msDecision.standardId(),
                                proficiency,
                                writeJson(evidence),
                                msDecision.decisionId(),
                                fileId
                        )
                        .update();
            }

            // 6) employee_certification (CERTIFICATION: CE###)
            for (ConfirmedDecision certDecision : strongestByStandardId(rowDecisions, StandardEntityType.CERTIFICATION).values()) {
                if (!standardValidator.exists(StandardEntityType.CERTIFICATION, certDecision.standardId())) {
                    continue;
                }
                LocalDate acquiredDate = parseDate(firstText(cells, "acquired_date", "acquiredDate", "취득일", "date"));
                jdbcClient.sql("""
                        INSERT INTO employee_certification (
                            id, employee_id, certification_id, acquired_date,
                            decision_id, source_file_id, is_active
                        )
                        VALUES (?, ?, ?, ?, ?, ?, TRUE)
                        ON CONFLICT ON CONSTRAINT uq_employee_certification DO UPDATE
                        SET decision_id = EXCLUDED.decision_id,
                            source_file_id = EXCLUDED.source_file_id,
                            is_active = TRUE
                        """)
                        .params(
                                newId("ecert"),
                                employeeId,
                                certDecision.standardId(),
                                toSqlDate(acquiredDate),
                                certDecision.decisionId(),
                                fileId
                        )
                        .update();
            }

            // 7) organization_membership + employee_assignment_item (TEAM)
            for (ConfirmedDecision teamDecision : strongestByStandardId(rowDecisions, StandardEntityType.TEAM).values()) {
                if (!standardValidator.exists(StandardEntityType.TEAM, teamDecision.standardId())) {
                    continue;
                }
                PeriodInfo period = parsePeriod(cells);
                LocalDate startDate = period.startDate();
                if (startDate == null && period.startMonth() != null) {
                    startDate = YearMonth.parse(period.startMonth()).atDay(1);
                }
                if (startDate == null) {
                    continue;
                }
                String membershipId = newId("om");
                String roleInOrg = firstText(cells, "role_in_org", "roleInOrg", "직책", "역할");
                boolean isCurrent = period.ongoing()
                        || period.endDate() == null
                        || (!startDate.isAfter(today) && !period.endDate().isBefore(today));

                jdbcClient.sql("""
                        INSERT INTO organization_membership (
                            id, employee_id, team_id, role_in_org, start_date, end_date,
                            is_current, is_primary, decision_id, source_file_id, is_active
                        )
                        VALUES (?, ?, ?, ?, ?, ?, ?, TRUE, ?, ?, TRUE)
                        """)
                        .params(
                                membershipId,
                                employeeId,
                                teamDecision.standardId(),
                                roleInOrg,
                                toSqlDate(startDate),
                                toSqlDate(period.endDate()),
                                isCurrent,
                                teamDecision.decisionId(),
                                fileId
                        )
                        .update();

                String assignmentItem = firstText(cells, "assignment_item", "assignmentItem", "수행업무", "주요업무");
                if (assignmentItem != null) {
                    jdbcClient.sql("""
                            INSERT INTO employee_assignment_item (
                                id, membership_id, assignment_item, source_row_id, source_file_id, is_active
                            )
                            VALUES (?, ?, ?, ?, ?, TRUE)
                            """)
                            .params(newId("eai"), membershipId, assignmentItem, row.sourceRowId(), fileId)
                            .update();
                }
            }

            // 8) 전처리 상세 전용 테이블 (core_competency / expert_activity / award)
            if (sectionScope.contains("competency") || sectionScope.contains("핵심역량")) {
                String sentence = firstText(cells, "sentence", "text", "핵심역량", "내용");
                if (sentence != null) {
                    jdbcClient.sql("""
                            INSERT INTO core_competency (id, employee_id, sentence, source_row_id, source_file_id, is_active)
                            VALUES (?, ?, ?, ?, ?, TRUE)
                            """)
                            .params(newId("cc"), employeeId, sentence, row.sourceRowId(), fileId)
                            .update();
                }
            } else if (sectionScope.contains("expert") || sectionScope.contains("activity") || sectionScope.contains("전문가활동")) {
                String title = firstText(cells, "title", "제목", "활동명");
                if (title != null) {
                    String scope = normalizeScope(firstText(cells, "scope", "구분"));
                    String activityType = normalizeActivityType(firstText(cells, "activity_type", "activityType", "유형"));
                    PeriodInfo period = parsePeriod(cells);
                    String description = firstText(cells, "description", "내용", "설명");
                    jdbcClient.sql("""
                            INSERT INTO expert_activity (
                                id, employee_id, title, scope, activity_type,
                                start_date, end_date, description, source_row_id, source_file_id, is_active
                            )
                            VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, TRUE)
                            """)
                            .params(
                                    newId("ea"),
                                    employeeId,
                                    title,
                                    scope,
                                    activityType,
                                    toSqlDate(period.startDate()),
                                    toSqlDate(period.endDate()),
                                    description,
                                    row.sourceRowId(),
                                    fileId
                            )
                            .update();
                }
            } else if (sectionScope.contains("award") || sectionScope.contains("포상") || sectionScope.contains("수상")) {
                String title = firstText(cells, "title", "수상명", "제목");
                if (title != null) {
                    LocalDate awardDate = parseDate(firstText(cells, "award_date", "awardDate", "수상일", "date"));
                    String awardedBy = firstText(cells, "awarded_by", "awardedBy", "수여기관");
                    String reason = firstText(cells, "reason", "사유", "내용");
                    jdbcClient.sql("""
                            INSERT INTO award (
                                id, employee_id, title, award_date, awarded_by, reason,
                                source_row_id, source_file_id, is_active
                            )
                            VALUES (?, ?, ?, ?, ?, ?, ?, ?, TRUE)
                            """)
                            .params(
                                    newId("awd"),
                                    employeeId,
                                    title,
                                    toSqlDate(awardDate),
                                    awardedBy,
                                    reason,
                                    row.sourceRowId(),
                                    fileId
                            )
                            .update();
                }
            }
        }
    }

    private void deactivatePreviousEmployeeFacts(String employeeId) {
        jdbcClient.sql("UPDATE participation SET is_active = FALSE WHERE employee_id = ? AND is_active = TRUE")
                .param(employeeId).update();
        jdbcClient.sql("UPDATE employee_job_skillset SET is_active = FALSE WHERE employee_id = ? AND is_active = TRUE")
                .param(employeeId).update();
        jdbcClient.sql("UPDATE employee_skill SET is_active = FALSE WHERE employee_id = ? AND is_active = TRUE")
                .param(employeeId).update();
        jdbcClient.sql("UPDATE employee_certification SET is_active = FALSE WHERE employee_id = ? AND is_active = TRUE")
                .param(employeeId).update();
        jdbcClient.sql("UPDATE core_competency SET is_active = FALSE WHERE employee_id = ? AND is_active = TRUE")
                .param(employeeId).update();
        jdbcClient.sql("UPDATE expert_activity SET is_active = FALSE WHERE employee_id = ? AND is_active = TRUE")
                .param(employeeId).update();
        jdbcClient.sql("UPDATE award SET is_active = FALSE WHERE employee_id = ? AND is_active = TRUE")
                .param(employeeId).update();
        jdbcClient.sql("""
                UPDATE employee_assignment_item eai
                SET is_active = FALSE
                FROM organization_membership om
                WHERE eai.membership_id = om.id
                  AND om.employee_id = ?
                  AND eai.source_file_id IS NOT NULL
                  AND eai.is_active = TRUE
                """)
                .param(employeeId).update();
        jdbcClient.sql("""
                UPDATE organization_membership
                SET is_active = FALSE
                WHERE employee_id = ?
                  AND source_file_id IS NOT NULL
                  AND is_active = TRUE
                """)
                .param(employeeId).update();
        jdbcClient.sql("DELETE FROM profile_career WHERE employee_id = ? AND source_file_id IS NOT NULL")
                .param(employeeId).update();
    }

    /**
     * 완료 파일이 철회({@code WITHDRAW})로 인해 {@code REVIEW_REQUIRED}로 되돌아갈 때
     * 해당 파일에서 투영된 확정 경력 사실만 비활성화한다 (공식 프로젝트 관계는 별도 판정 단위로 관리).
     */
    public void deactivateFactsBySourceFile(String fileId) {
        jdbcClient.sql("UPDATE participation SET is_active = FALSE WHERE source_file_id = ? AND is_active = TRUE")
                .param(fileId).update();
        jdbcClient.sql("UPDATE employee_job_skillset SET is_active = FALSE WHERE source_file_id = ? AND is_active = TRUE")
                .param(fileId).update();
        jdbcClient.sql("UPDATE employee_skill SET is_active = FALSE WHERE source_file_id = ? AND is_active = TRUE")
                .param(fileId).update();
        jdbcClient.sql("UPDATE employee_certification SET is_active = FALSE WHERE source_file_id = ? AND is_active = TRUE")
                .param(fileId).update();
        jdbcClient.sql("UPDATE core_competency SET is_active = FALSE WHERE source_file_id = ? AND is_active = TRUE")
                .param(fileId).update();
        jdbcClient.sql("UPDATE expert_activity SET is_active = FALSE WHERE source_file_id = ? AND is_active = TRUE")
                .param(fileId).update();
        jdbcClient.sql("UPDATE award SET is_active = FALSE WHERE source_file_id = ? AND is_active = TRUE")
                .param(fileId).update();
        jdbcClient.sql("UPDATE employee_assignment_item SET is_active = FALSE WHERE source_file_id = ? AND is_active = TRUE")
                .param(fileId).update();
        jdbcClient.sql("UPDATE organization_membership SET is_active = FALSE WHERE source_file_id = ? AND is_active = TRUE")
                .param(fileId).update();
        jdbcClient.sql("DELETE FROM profile_career WHERE source_file_id = ?")
                .param(fileId).update();
    }

    private void upsertProfileCareer(
            String employeeId,
            BigDecimal totalYears,
            BigDecimal tenureYears,
            String sourceRowId,
            String fileId
    ) {
        jdbcClient.sql("""
                INSERT INTO profile_career (employee_id, total_years, tenure_years, source_row_id, source_file_id)
                VALUES (?, ?, ?, ?, ?)
                ON CONFLICT (employee_id) DO UPDATE
                SET total_years = COALESCE(EXCLUDED.total_years, profile_career.total_years),
                    tenure_years = COALESCE(EXCLUDED.tenure_years, profile_career.tenure_years),
                    source_row_id = EXCLUDED.source_row_id,
                    source_file_id = EXCLUDED.source_file_id
                """)
                .params(employeeId, totalYears, tenureYears, sourceRowId, fileId)
                .update();
    }

    private LatestJobRef markLatestJobGraphSyncPending(String fileId) {
        return jdbcClient.sql("""
                UPDATE processing_job
                SET graph_sync_status = 'PENDING',
                    graph_target_revision = graph_target_revision + 1,
                    graph_sync_error = NULL,
                    graph_sync_updated_at = NOW()
                WHERE id = (
                    SELECT id
                    FROM processing_job
                    WHERE file_id = ?
                    ORDER BY attempt DESC
                    LIMIT 1
                )
                RETURNING id, graph_target_revision
                """)
                .param(fileId)
                .query((rs, rowNum) -> new LatestJobRef(rs.getString("id"), rs.getInt("graph_target_revision")))
                .optional()
                .orElse(null);
    }

    private Optional<FileMeta> findFileMeta(String fileId) {
        return jdbcClient.sql("""
                SELECT id, employee_id, version, status
                FROM profile_file
                WHERE id = ?
                """)
                .param(fileId)
                .query((rs, rowNum) -> new FileMeta(
                        rs.getString("id"),
                        rs.getString("employee_id"),
                        rs.getInt("version"),
                        rs.getString("status")
                ))
                .optional();
    }

    private List<SourceRowData> loadSourceRows(String fileId) {
        return jdbcClient.sql("""
                SELECT id, line, section, subsection, cells::text AS cells_json
                FROM source_row
                WHERE file_id = ?
                ORDER BY line ASC, id ASC
                """)
                .param(fileId)
                .query((rs, rowNum) -> new SourceRowData(
                        rs.getString("id"),
                        rs.getInt("line"),
                        rs.getString("section"),
                        rs.getString("subsection"),
                        parseJsonMap(rs.getString("cells_json"))
                ))
                .list();
    }

    private List<ConfirmedDecision> loadConfirmedDecisions(String fileId) {
        return jdbcClient.sql("""
                SELECT dl.id,
                       dl.source_row_id,
                       dl.entity_type,
                       dl.standard_id,
                       dl.status,
                       dl.raw_text,
                       dl.confidence,
                       dl.evidence_sentence
                FROM decision_log dl
                JOIN source_row sr ON sr.id = dl.source_row_id
                WHERE sr.file_id = ?
                  AND dl.is_latest = TRUE
                  AND dl.status IN ('AUTO_CONFIRMED', 'HR_CONFIRMED')
                  AND dl.standard_id IS NOT NULL
                ORDER BY sr.line ASC, dl.id ASC
                """)
                .param(fileId)
                .query((rs, rowNum) -> new ConfirmedDecision(
                        rs.getString("id"),
                        rs.getString("source_row_id"),
                        StandardEntityType.valueOf(rs.getString("entity_type")),
                        rs.getString("standard_id"),
                        DecisionStatus.valueOf(rs.getString("status")),
                        rs.getString("raw_text"),
                        rs.getBigDecimal("confidence"),
                        rs.getString("evidence_sentence")
                ))
                .list();
    }

    private static Map<String, ConfirmedDecision> strongestByStandardId(
            List<ConfirmedDecision> decisions,
            StandardEntityType type
    ) {
        Map<String, ConfirmedDecision> result = new LinkedHashMap<>();
        Comparator<ConfirmedDecision> comparator = Comparator
                .comparingInt((ConfirmedDecision d) -> d.status() == DecisionStatus.HR_CONFIRMED ? 1 : 0)
                .thenComparingDouble(d -> d.confidence() == null ? 0.0 : d.confidence().doubleValue());
        for (ConfirmedDecision d : decisions) {
            if (d.entityType() != type || d.standardId() == null) {
                continue;
            }
            result.merge(d.standardId(), d, (first, second) -> comparator.compare(second, first) > 0 ? second : first);
        }
        return result;
    }

    private static PeriodInfo parsePeriod(Map<String, Object> cells) {
        String rawStart = firstText(cells, "start_date", "startDate", "start", "시작일", "start_month", "startMonth");
        String rawEnd = firstText(cells, "end_date", "endDate", "end", "종료일", "end_month", "endMonth");
        String rawPeriod = firstText(cells, "period", "기간", "참여기간");

        if (rawStart == null && rawEnd == null && rawPeriod != null) {
            String[] parts = rawPeriod.split("\\s*[~\\-–—]\\s*", 2);
            rawStart = parts[0].trim();
            if (parts.length > 1) {
                rawEnd = parts[1].trim();
            }
        }

        boolean ongoing = parseBoolean(cells, "is_ongoing", "ongoing")
                || isOngoingText(rawEnd);
        LocalDate startDate = parseDate(rawStart);
        String startMonth = parseYearMonth(rawStart, startDate);

        LocalDate endDate = ongoing ? null : parseDate(rawEnd);
        String endMonth = ongoing ? null : parseYearMonth(rawEnd, endDate);

        if (startDate != null && endDate != null && endDate.isBefore(startDate)) {
            endDate = null;
        }
        return new PeriodInfo(startDate, endDate, startMonth, endMonth, ongoing);
    }

    private static boolean isOngoingText(String text) {
        if (text == null) {
            return false;
        }
        String lower = text.trim().toLowerCase(Locale.ROOT);
        return lower.contains("진행") || lower.contains("현재") || lower.equals("present")
                || lower.equals("ongoing") || lower.equals("now");
    }

    private static LocalDate parseDate(String text) {
        if (text == null || text.isBlank()) {
            return null;
        }
        String trimmed = text.trim();
        Matcher m = FULL_DATE_PATTERN.matcher(trimmed);
        if (!m.find()) {
            m = COMPACT_DATE_PATTERN.matcher(trimmed);
            if (!m.find()) {
                return null;
            }
        }
        try {
            int year = Integer.parseInt(m.group(1));
            int month = Integer.parseInt(m.group(2));
            int day = Integer.parseInt(m.group(3));
            return LocalDate.of(year, month, day);
        } catch (RuntimeException e) {
            return null;
        }
    }

    private static String parseYearMonth(String text, LocalDate parsedDate) {
        if (parsedDate != null) {
            return YearMonth.from(parsedDate).format(YM_FMT);
        }
        if (text == null || text.isBlank()) {
            return null;
        }
        String trimmed = text.trim();
        Matcher m = YEAR_MONTH_PATTERN.matcher(trimmed);
        if (!m.find()) {
            m = COMPACT_YEAR_MONTH_PATTERN.matcher(trimmed);
            if (!m.find()) {
                return null;
            }
        }
        try {
            int year = Integer.parseInt(m.group(1));
            int month = Integer.parseInt(m.group(2));
            return YearMonth.of(year, month).format(YM_FMT);
        } catch (java.time.DateTimeException | NumberFormatException e) {
            return null;
        }
    }

    private static int parseLevel(Map<String, Object> cells) {
        Integer raw = parseInteger(
                cells,
                "level", "레벨", "lv",
                "스킬셋 수준", "스킬셋수준", "스킬셋레벨", "스킬셋 레벨"
        );
        if (raw == null) {
            return 1;
        }
        return Math.max(1, Math.min(5, raw));
    }

    private static Integer parseCareerMonths(Map<String, Object> cells) {
        String raw = firstText(
                cells,
                "career_months", "careerMonths", "경력개월",
                "직무별 경력", "직무별경력", "경력"
        );
        if (raw == null) {
            return null;
        }
        Matcher ym = KOREAN_YEARS_PATTERN.matcher(raw);
        Matcher mm = KOREAN_MONTHS_PATTERN.matcher(raw);
        boolean hasYears = ym.find();
        boolean hasMonths = mm.find();
        if (hasYears || hasMonths) {
            int total = 0;
            if (hasYears) {
                total += (int) Math.round(Double.parseDouble(ym.group(1)) * 12.0);
            }
            if (hasMonths) {
                total += Integer.parseInt(mm.group(1));
            }
            return total < 0 ? null : total;
        }
        Matcher num = NUMBER_PATTERN.matcher(raw);
        if (!num.find()) {
            return null;
        }
        try {
            int value = new BigDecimal(num.group(1)).intValue();
            return value < 0 ? null : value;
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private static String resolveJobSourceKind(String section) {
        if (section.contains("profile_job") || section.equals("프로필")) {
            return "PROFILE_JOB";
        }
        if (section.contains("member_job") || section.contains("보유역량")) {
            return "MEMBER_JOB";
        }
        return "MERGED";
    }

    private static String parseProficiency(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String normalized = raw.trim().toUpperCase(Locale.ROOT);
        return switch (normalized) {
            case "HIGH", "상", "고급", "상급" -> "HIGH";
            case "MEDIUM", "MID", "중", "중급" -> "MEDIUM";
            case "LOW", "하", "초급", "하급" -> "LOW";
            default -> null;
        };
    }

    private static String normalizeScope(String raw) {
        if (raw == null) {
            return null;
        }
        String trimmed = raw.trim();
        return ("사내".equals(trimmed) || "대외".equals(trimmed)) ? trimmed : null;
    }

    private static String normalizeActivityType(String raw) {
        if (raw == null) {
            return null;
        }
        String trimmed = raw.trim();
        return ("강의".equals(trimmed) || "기술자문".equals(trimmed) || "기타".equals(trimmed)) ? trimmed : "기타";
    }

    private static String firstText(Map<String, Object> map, String... keys) {
        if (map == null || map.isEmpty()) {
            return null;
        }
        for (String key : keys) {
            Object val = map.get(key);
            if (val != null) {
                String text = String.valueOf(val).trim();
                if (!text.isEmpty() && !"null".equalsIgnoreCase(text)) {
                    return text;
                }
            }
        }
        return null;
    }

    private static BigDecimal parseDecimal(Map<String, Object> map, String... keys) {
        String raw = firstText(map, keys);
        if (raw == null) {
            return null;
        }
        Matcher m = NUMBER_PATTERN.matcher(raw);
        if (!m.find()) {
            return null;
        }
        try {
            BigDecimal value = new BigDecimal(m.group(1));
            return value.compareTo(BigDecimal.ZERO) < 0 ? null : value;
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private static Integer parseInteger(Map<String, Object> map, String... keys) {
        BigDecimal dec = parseDecimal(map, keys);
        return dec == null ? null : dec.intValue();
    }

    private static boolean parseBoolean(Map<String, Object> map, String... keys) {
        if (map == null) {
            return false;
        }
        for (String key : keys) {
            Object val = map.get(key);
            if (val instanceof Boolean b && b) {
                return true;
            }
            if (val instanceof String s && "true".equalsIgnoreCase(s.trim())) {
                return true;
            }
        }
        return false;
    }

    private static Date toSqlDate(LocalDate date) {
        return date == null ? null : Date.valueOf(date);
    }

    private Map<String, Object> parseJsonMap(String json) {
        if (json == null || json.isBlank()) {
            return Map.of();
        }
        try {
            Map<String, Object> parsed = objectMapper.readValue(json, MAP_TYPE);
            return parsed == null ? Map.of() : parsed;
        } catch (Exception e) {
            return Map.of();
        }
    }

    private String writeJson(Object obj) {
        return objectMapper.writeValueAsString(obj);
    }

    private static String newId(String prefix) {
        return prefix + "-" + UUID.randomUUID().toString().replace("-", "");
    }

    private record FileMeta(String fileId, String employeeId, int version, String status) {
    }

    private record LatestJobRef(String jobId, int targetRevision) {
    }

    private record SourceRowData(
            String sourceRowId,
            int line,
            String section,
            String subsection,
            Map<String, Object> cells
    ) {
    }

    private record ConfirmedDecision(
            String decisionId,
            String sourceRowId,
            StandardEntityType entityType,
            String standardId,
            DecisionStatus status,
            String rawText,
            BigDecimal confidence,
            String evidenceSentence
    ) {
    }

    private record PeriodInfo(
            LocalDate startDate,
            LocalDate endDate,
            String startMonth,
            String endMonth,
            boolean ongoing
    ) {
    }
}
