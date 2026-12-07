package com.jevra.server.employee;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import com.jevra.server.TestcontainersConfiguration;
import com.jevra.server.auth.AccessTokenIssuer;
import com.jevra.server.user.Role;
import com.jevra.server.user.User;
import com.jevra.server.user.UserRepository;
import java.sql.Date;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.transaction.annotation.Transactional;

/**
 * #109 (JEV-169) API-034 직원 목록, API-035 통합 프로필 상세 모달, API-036 PM 투입 가능 여부 조회 통합 테스트.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
@Transactional
class EmployeeProfileAvailabilityApiTests {

    @Autowired
    MockMvc mockMvc;

    @Autowired
    AccessTokenIssuer accessTokenIssuer;

    @Autowired
    UserRepository userRepository;

    @Autowired
    JdbcTemplate jdbcTemplate;

    @Test
    void 미인증_요청은_세_엔드포인트_모두_401을_반환한다() throws Exception {
        mockMvc.perform(get("/api/v1/employees"))
                .andExpect(status().isUnauthorized());
        mockMvc.perform(get("/api/v1/employees/V001"))
                .andExpect(status().isUnauthorized());
        mockMvc.perform(get("/api/v1/availability/employees")
                        .param("startDate", "2026-05-01")
                        .param("endDate", "2026-06-30"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void 역할별_스코프와_필터에_따라_직원_목록과_상세_접근을_제어한다() throws Exception {
        String tag = uniqueTag();
        String teamA = seedTeam("알파팀-" + tag);
        String teamB = seedTeam("베타팀-" + tag);

        String leadEmp = "E_TL_" + tag;
        String memberEmp = "E_M1_" + tag;
        String otherEmp = "E_O1_" + tag;

        seedEmployee(leadEmp, "김팀장-" + tag, teamA);
        seedEmployee(memberEmp, "이팀원-" + tag, teamA);
        seedEmployee(otherEmp, "박타팀-" + tag, teamB);
        jdbcTemplate.update("UPDATE team SET leader_employee_id = ? WHERE id = ?", leadEmp, teamA);

        seedOrgMembership(leadEmp, teamA, true, true);
        seedOrgMembership(memberEmp, teamA, true, true);
        seedOrgMembership(otherEmp, teamB, true, true);

        seedProfileCareer(memberEmp, 7.5, 4.2);

        String tcId = seedTechCategory("언어-" + tag);
        String javaSkill = seedSkill("Java-" + tag);
        String kotlinSkill = seedSkill("Kotlin-" + tag);
        String msJava = seedMemberSkill("Java-" + tag, tcId);
        String msKotlin = seedMemberSkill("Kotlin-" + tag, tcId);
        seedEmployeeSkill(memberEmp, msKotlin, "MEDIUM", true);
        seedEmployeeSkill(memberEmp, msJava, "HIGH", true);

        User hr = createUser(Role.HR, "HR-" + tag, null);
        User pm = createUser(Role.PM, "PM-" + tag, null);
        User teamLead = createUser(Role.TEAM_LEAD, "팀장-" + tag, leadEmp);
        User employee = createUser(Role.EMPLOYEE, "팀원-" + tag, memberEmp);

        // 1) HR & PM: q=tag로 3명 모두 조회
        for (User fullUser : List.of(hr, pm)) {
            MvcResult res = mockMvc.perform(get("/api/v1/employees")
                            .param("q", tag)
                            .header(HttpHeaders.AUTHORIZATION, bearer(fullUser)))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.totalElements").value(3))
                    .andReturn();
            List<String> ids = JsonPath.read(res.getResponse().getContentAsString(), "$.items[*].employeeId");
            assertThat(ids).containsExactlyInAnyOrder(leadEmp, memberEmp, otherEmp);
        }

        // 2) teamId 필터 + topSkills 정렬 확인 (HIGH 우선)
        mockMvc.perform(get("/api/v1/employees")
                        .param("q", "이팀원-" + tag)
                        .param("teamId", teamA)
                        .header(HttpHeaders.AUTHORIZATION, bearer(hr)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalElements").value(1))
                .andExpect(jsonPath("$.items[0].employeeId").value(memberEmp))
                .andExpect(jsonPath("$.items[0].currentTeamId").value(teamA))
                .andExpect(jsonPath("$.items[0].currentTeamName").value("알파팀-" + tag))
                .andExpect(jsonPath("$.items[0].totalYears").value(7.5))
                .andExpect(jsonPath("$.items[0].topSkills[0]").value("Java-" + tag))
                .andExpect(jsonPath("$.items[0].topSkills[1]").value("Kotlin-" + tag));

        // 3) TEAM_LEAD: 담당 팀원 + 본인만 조회, 타팀 상세 접근 시 403
        MvcResult leadRes = mockMvc.perform(get("/api/v1/employees")
                        .param("q", tag)
                        .header(HttpHeaders.AUTHORIZATION, bearer(teamLead)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalElements").value(2))
                .andReturn();
        List<String> leadIds = JsonPath.read(leadRes.getResponse().getContentAsString(), "$.items[*].employeeId");
        assertThat(leadIds).containsExactlyInAnyOrder(leadEmp, memberEmp);

        mockMvc.perform(get("/api/v1/employees/{employeeId}", memberEmp)
                        .header(HttpHeaders.AUTHORIZATION, bearer(teamLead)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.employeeId").value(memberEmp));

        mockMvc.perform(get("/api/v1/employees/{employeeId}", otherEmp)
                        .header(HttpHeaders.AUTHORIZATION, bearer(teamLead)))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("AUTH_FORBIDDEN"));

        // 4) EMPLOYEE: 본인만 조회, 타인 상세 접근 시 403
        mockMvc.perform(get("/api/v1/employees")
                        .param("q", tag)
                        .header(HttpHeaders.AUTHORIZATION, bearer(employee)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalElements").value(1))
                .andExpect(jsonPath("$.items[0].employeeId").value(memberEmp));

        mockMvc.perform(get("/api/v1/employees/{employeeId}", leadEmp)
                        .header(HttpHeaders.AUTHORIZATION, bearer(employee)))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("AUTH_FORBIDDEN"));

        // 5) 미존재 직원 상세: 404
        mockMvc.perform(get("/api/v1/employees/{employeeId}", "EMP_MISSING_" + tag)
                        .header(HttpHeaders.AUTHORIZATION, bearer(hr)))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("EMPLOYEE_NOT_FOUND"));
    }

    @Test
    void 직원_통합_프로필_상세는_확정_경력_전체와_검토중_배지_항목을_반환한다() throws Exception {
        String tag = uniqueTag();
        User hr = createUser(Role.HR, "HR-" + tag, null);
        String teamId = seedTeam("플랫폼팀-" + tag);
        String empId = "E_DET_" + tag;
        seedEmployee(empId, "정전문-" + tag, teamId);
        seedOrgMembership(empId, teamId, true, true);

        // 활성 확정 파일 + 검토 대기 파일
        String activeFile = seedProfileFile(empId, 1, "COMPLETED", true, hr.id());
        String reviewFile = seedProfileFile(empId, 2, "REVIEW_REQUIRED", false, hr.id());
        String activeRow = seedSourceRow(activeFile, empId, 12, "project");
        String reviewRow = seedSourceRow(reviewFile, empId, 25, "project");

        // 경력 요약
        seedProfileCareer(empId, 12.5, 8.3);

        // 직무/스킬셋 (표준 정의·역할 범위 포함)
        String jobId = seedJob("Architect-" + tag, "IT 아키텍처 설계 표준 정의");
        String gradeId = ensureJobGrade("G4", "Expert", 4);
        String skillsetId = seedSkillset(jobId, "Infra Architect-" + tag, "인프라 표준 및 운영 절차 수립");
        seedEmployeeJobSkillset(empId, gradeId, skillsetId, 5, 132, LocalDate.of(2021, 6, 5), activeRow, activeFile, true);

        // 보유기술
        String tcId = seedTechCategory("백엔드-" + tag);
        String javaSkill = seedSkill("Java-" + tag);
        String msJava = seedMemberSkill("Java-" + tag, tcId);
        seedEmployeeSkill(empId, msJava, "HIGH", true);

        // 프로젝트 수행이력 (활성 1건 + 비활성 1건 — 비활성은 제외되어야 함)
        String projectId = seedProject("차세대 플랫폼-" + tag);
        String clientId = seedClient("한국철도공사-" + tag);
        String domainId = seedDomain("공공-" + tag);
        seedProjectClient(projectId, clientId);
        seedProjectDomain(projectId, domainId);

        String roleId = seedRole("AA-" + tag);
        String decConfirmed = seedDecision(activeRow, "project", 0, "차세대 플랫폼", "PROJECT", projectId, "HR_CONFIRMED", null, true);
        String activePart = seedParticipation(
                empId, projectId, LocalDate.of(2024, 1, 1), LocalDate.of(2024, 12, 31),
                null, null, false, "DIRECT", "MSA 전환 리딩", activeRow, decConfirmed, activeFile, true
        );
        seedParticipationRole(activePart, roleId);
        seedParticipationSkill(activePart, javaSkill);

        String inactivePart = seedParticipation(
                empId, projectId, LocalDate.of(2020, 1, 1), LocalDate.of(2020, 6, 30),
                null, null, false, "DIRECT", "이전 비활성 기록", activeRow, decConfirmed, activeFile, false
        );
        seedParticipationRole(inactivePart, roleId);

        // 핵심역량, 자격증, 전문가활동, 포상
        jdbcTemplate.update(
                "INSERT INTO core_competency (id, employee_id, sentence, source_row_id, source_file_id, is_active) VALUES (?, ?, ?, ?, ?, TRUE)",
                "cc-" + tag, empId, "대규모 클라우드 아키텍처 설계 역량", activeRow, activeFile
        );
        String certMaster = seedCertification("정보처리기사-" + tag);
        jdbcTemplate.update(
                "INSERT INTO employee_certification (id, employee_id, certification_id, acquired_date, source_file_id, is_active) VALUES (?, ?, ?, ?, ?, TRUE)",
                "ec-" + tag, empId, certMaster, Date.valueOf(LocalDate.of(2019, 5, 20)), activeFile
        );
        jdbcTemplate.update(
                "INSERT INTO expert_activity (id, employee_id, title, scope, activity_type, start_date, description, source_row_id, source_file_id, is_active) VALUES (?, ?, ?, '사내', '강의', ?, ?, ?, ?, TRUE)",
                "ea-" + tag, empId, "클라우드 아키텍처 세미나", Date.valueOf(LocalDate.of(2024, 9, 1)), "사내 기술 공유", activeRow, activeFile
        );
        jdbcTemplate.update(
                "INSERT INTO award (id, employee_id, title, award_date, awarded_by, reason, source_row_id, source_file_id, is_active) VALUES (?, ?, ?, ?, ?, ?, ?, ?, TRUE)",
                "aw-" + tag, empId, "우수 PJT 포상", Date.valueOf(LocalDate.of(2024, 12, 20)), "부문장", "차세대 성공 오픈", activeRow, activeFile
        );

        // 검토 중(REVIEW_REQUIRED) 판정 1건
        String pendingDec = seedDecision(reviewRow, "role", 0, "InfraSA", "ROLE", null, "REVIEW_REQUIRED", "LOW_CONFIDENCE", true);

        mockMvc.perform(get("/api/v1/employees/{employeeId}", empId)
                        .header(HttpHeaders.AUTHORIZATION, bearer(hr)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.employeeId").value(empId))
                .andExpect(jsonPath("$.name").value("정전문-" + tag))
                .andExpect(jsonPath("$.currentTeam.teamId").value(teamId))
                .andExpect(jsonPath("$.career.totalYears").value(12.5))
                .andExpect(jsonPath("$.career.tenureYears").value(8.3))
                .andExpect(jsonPath("$.jobSkillsets.length()").value(1))
                .andExpect(jsonPath("$.jobSkillsets[0].jobName").value("Architect-" + tag))
                .andExpect(jsonPath("$.jobSkillsets[0].jobDefinition").value("IT 아키텍처 설계 표준 정의"))
                .andExpect(jsonPath("$.jobSkillsets[0].skillsetName").value("Infra Architect-" + tag))
                .andExpect(jsonPath("$.jobSkillsets[0].skillsetScope").value("인프라 표준 및 운영 절차 수립"))
                .andExpect(jsonPath("$.jobSkillsets[0].level").value(5))
                .andExpect(jsonPath("$.jobSkillsets[0].careerMonths").value(132))
                .andExpect(jsonPath("$.currentSkills.length()").value(1))
                .andExpect(jsonPath("$.currentSkills[0].skillName").value("Java-" + tag))
                .andExpect(jsonPath("$.currentSkills[0].proficiency").value(3))
                .andExpect(jsonPath("$.participations.length()").value(1))
                .andExpect(jsonPath("$.participations[0].participationId").value(activePart))
                .andExpect(jsonPath("$.participations[0].clients[0].clientId").value(clientId))
                .andExpect(jsonPath("$.participations[0].clients[0].name").value("한국철도공사-" + tag))
                .andExpect(jsonPath("$.participations[0].domains[0].domainId").value(domainId))
                .andExpect(jsonPath("$.participations[0].domains[0].name").value("공공-" + tag))
                .andExpect(jsonPath("$.participations[0].roles[0].name").value("AA-" + tag))
                .andExpect(jsonPath("$.participations[0].skills[0].name").value("Java-" + tag))
                .andExpect(jsonPath("$.coreCompetencies[0].sentence").value("대규모 클라우드 아키텍처 설계 역량"))
                .andExpect(jsonPath("$.certifications[0].name").value("정보처리기사-" + tag))
                .andExpect(jsonPath("$.expertActivities[0].title").value("클라우드 아키텍처 세미나"))
                .andExpect(jsonPath("$.awards[0].title").value("우수 PJT 포상"))
                .andExpect(jsonPath("$.pendingReviewItems.length()").value(1))
                .andExpect(jsonPath("$.pendingReviewItems[0].decisionId").value(pendingDec))
                .andExpect(jsonPath("$.pendingReviewItems[0].rawText").value("InfraSA"));
    }

    @Test
    void PM_투입_가능_여부는_3종_상태와_월단위_종료일_문구_및_기술_합집합_필터를_정확히_판정한다() throws Exception {
        String tag = uniqueTag();
        User pm = createUser(Role.PM, "PM-" + tag, null);
        User hr = createUser(Role.HR, "HR-" + tag, null);
        String teamId = seedTeam("가용성팀-" + tag);

        String empAvailable = "E_AV1_" + tag;
        String empUnavailable = "E_AV2_" + tag;
        String empMonthConfirm = "E_AV3_" + tag;
        String empPendingReview = "E_AV4_" + tag;

        seedEmployee(empAvailable, "가용자-" + tag, teamId);
        seedEmployee(empUnavailable, "투입중-" + tag, teamId);
        seedEmployee(empMonthConfirm, "월종료-" + tag, teamId);
        seedEmployee(empPendingReview, "미확정-" + tag, teamId);
        for (String emp : List.of(empAvailable, empUnavailable, empMonthConfirm, empPendingReview)) {
            seedOrgMembership(emp, teamId, true, true);
        }

        String tcId = seedTechCategory("가용기술-" + tag);
        String javaSkill = seedSkill("JavaAv-" + tag);
        String msJava = seedMemberSkill("JavaAv-" + tag, tcId);
        String projectId = seedProject("가용프로젝트-" + tag);

        // 1) empAvailable: 2026-04-30 종료 + 보유기술(employee_skill)로 Java 보유 → AVAILABLE
        String f1 = seedProfileFile(empAvailable, 1, "COMPLETED", true, hr.id());
        String r1 = seedSourceRow(f1, empAvailable, 10, "project");
        String d1 = seedDecision(r1, "project", 0, "P1", "PROJECT", projectId, "HR_CONFIRMED", null, true);
        seedParticipation(
                empAvailable, projectId, LocalDate.of(2025, 1, 1), LocalDate.of(2026, 4, 30),
                null, null, false, "DIRECT", null, r1, d1, f1, true
        );
        // 단순 언급(MENTION)은 투입 불가 판정에 영향 없음
        seedParticipation(
                empAvailable, projectId, LocalDate.of(2026, 5, 1), LocalDate.of(2026, 8, 31),
                null, null, false, "MENTION", null, r1, d1, f1, true
        );
        seedEmployeeSkill(empAvailable, msJava, "HIGH", true);

        // 2) empUnavailable: is_ongoing = true + 수행기술(participation_skill)로만 Java 보유 → UNAVAILABLE
        String f2 = seedProfileFile(empUnavailable, 1, "COMPLETED", true, hr.id());
        String r2 = seedSourceRow(f2, empUnavailable, 10, "project");
        String d2 = seedDecision(r2, "project", 0, "P2", "PROJECT", projectId, "HR_CONFIRMED", null, true);
        String p2 = seedParticipation(
                empUnavailable, projectId, LocalDate.of(2026, 1, 1), null,
                null, null, true, "DIRECT", null, r2, d2, f2, true
        );
        seedParticipationSkill(p2, javaSkill);

        // 3) empMonthConfirm: end_month = '2026-05' (end_date null) → NEEDS_CONFIRMATION ("5월 종료 예정(정확한 일자 확인 필요)")
        String f3 = seedProfileFile(empMonthConfirm, 1, "COMPLETED", true, hr.id());
        String r3 = seedSourceRow(f3, empMonthConfirm, 10, "project");
        String d3 = seedDecision(r3, "project", 0, "P3", "PROJECT", projectId, "HR_CONFIRMED", null, true);
        seedParticipation(
                empMonthConfirm, projectId, null, null,
                "2026-01", "2026-05", false, "DIRECT", null, r3, d3, f3, true
        );

        // 4) empPendingReview: 확정 참여는 없으나 PROJECT 검토 대기 항목 존재 → NEEDS_CONFIRMATION
        String f4 = seedProfileFile(empPendingReview, 1, "REVIEW_REQUIRED", false, hr.id());
        String r4 = seedSourceRow(f4, empPendingReview, 10, "project");
        seedDecision(r4, "project", 0, "미확인프로젝트", "PROJECT", null, "REVIEW_REQUIRED", "LOW_CONFIDENCE", true);

        // 전체 조회 (teamId로 격리, 2026-05-15 ~ 2026-06-30)
        mockMvc.perform(get("/api/v1/availability/employees")
                        .param("startDate", "2026-05-15")
                        .param("endDate", "2026-06-30")
                        .param("teamId", teamId)
                        .header(HttpHeaders.AUTHORIZATION, bearer(pm)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalElements").value(4))
                .andExpect(jsonPath("$.items[?(@.employeeId == '" + empAvailable + "')].status").value("AVAILABLE"))
                .andExpect(jsonPath("$.items[?(@.employeeId == '" + empUnavailable + "')].status").value("UNAVAILABLE"))
                .andExpect(jsonPath("$.items[?(@.employeeId == '" + empMonthConfirm + "')].status").value("NEEDS_CONFIRMATION"))
                .andExpect(jsonPath("$.items[?(@.employeeId == '" + empMonthConfirm + "')].statusMessage")
                        .value("5월 종료 예정(정확한 일자 확인 필요)"))
                .andExpect(jsonPath("$.items[?(@.employeeId == '" + empPendingReview + "')].status").value("NEEDS_CONFIRMATION"));

        // 월 단위 조회(startMonth/endMonth)에서도 2026-05 종료 예정은 NEEDS_CONFIRMATION
        mockMvc.perform(get("/api/v1/availability/employees")
                        .param("startMonth", "2026-05")
                        .param("endMonth", "2026-06")
                        .param("teamId", teamId)
                        .param("status", "NEEDS_CONFIRMATION")
                        .header(HttpHeaders.AUTHORIZATION, bearer(pm)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalElements").value(2));

        // 기술 필터 (보유기술 MS### → empAvailable, 수행기술 S### → empUnavailable)
        mockMvc.perform(get("/api/v1/availability/employees")
                        .param("startDate", "2026-05-15")
                        .param("endDate", "2026-06-30")
                        .param("teamId", teamId)
                        .param("skillIds", msJava)
                        .header(HttpHeaders.AUTHORIZATION, bearer(pm)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalElements").value(1))
                .andExpect(jsonPath("$.items[0].employeeId").value(empAvailable));

        mockMvc.perform(get("/api/v1/availability/employees")
                        .param("startDate", "2026-05-15")
                        .param("endDate", "2026-06-30")
                        .param("teamId", teamId)
                        .param("skillIds", javaSkill)
                        .header(HttpHeaders.AUTHORIZATION, bearer(pm)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalElements").value(1))
                .andExpect(jsonPath("$.items[0].employeeId").value(empUnavailable));
    }

    @Test
    void 투입_가능_여부_조회시_기간_누락_역전_혼용은_400을_반환한다() throws Exception {
        String tag = uniqueTag();
        User pm = createUser(Role.PM, "PM-" + tag, null);
        String token = bearer(pm);

        // 기간 누락
        mockMvc.perform(get("/api/v1/availability/employees")
                        .header(HttpHeaders.AUTHORIZATION, token))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("CLIENT_VALIDATION_ERROR"));

        // 날짜 역전
        mockMvc.perform(get("/api/v1/availability/employees")
                        .param("startDate", "2026-06-01")
                        .param("endDate", "2026-05-01")
                        .header(HttpHeaders.AUTHORIZATION, token))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("CLIENT_VALIDATION_ERROR"));

        // 월 역전
        mockMvc.perform(get("/api/v1/availability/employees")
                        .param("startMonth", "2026-07")
                        .param("endMonth", "2026-05")
                        .header(HttpHeaders.AUTHORIZATION, token))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("CLIENT_VALIDATION_ERROR"));

        // 날짜 + 월 혼용
        mockMvc.perform(get("/api/v1/availability/employees")
                        .param("startDate", "2026-05-01")
                        .param("endDate", "2026-06-01")
                        .param("startMonth", "2026-05")
                        .param("endMonth", "2026-06")
                        .header(HttpHeaders.AUTHORIZATION, token))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("CLIENT_VALIDATION_ERROR"));

        // 잘못된 status
        mockMvc.perform(get("/api/v1/availability/employees")
                        .param("startDate", "2026-05-01")
                        .param("endDate", "2026-06-01")
                        .param("status", "UNKNOWN")
                        .header(HttpHeaders.AUTHORIZATION, token))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("CLIENT_VALIDATION_ERROR"));
    }

    @Test
    void 확정_경력이_없는_직원은_NEEDS_CONFIRMATION으로_판정되고_MENTION_INFERRED_기술은_수행기술에서_제외된다() throws Exception {
        String tag = uniqueTag();
        User pm = createUser(Role.PM, "PM-" + tag, null);
        User hr = createUser(Role.HR, "HR-" + tag, null);
        String teamId = seedTeam("검증팀-" + tag);

        String empNoProfile = "E_NOPF_" + tag;
        String empMentionOnly = "E_MNT_" + tag;
        String empDirectSkill = "E_DIR_" + tag;

        seedEmployee(empNoProfile, "신규입사-" + tag, teamId);
        seedEmployee(empMentionOnly, "단순언급-" + tag, teamId);
        seedEmployee(empDirectSkill, "직접수행-" + tag, teamId);
        for (String emp : List.of(empNoProfile, empMentionOnly, empDirectSkill)) {
            seedOrgMembership(emp, teamId, true, true);
        }

        String k8sSkill = seedSkill("Kubernetes-" + tag);
        String projectId = seedProject("플랫폼프로젝트-" + tag);

        // 1) empNoProfile: 확정 프로필(profile_file COMPLETED+active)이 전혀 없음 → NEEDS_CONFIRMATION
        // 2) empMentionOnly: 확정 프로필 존재, 참여는 DIRECT이나 기술 관계는 MENTION / INFERRED → 수행기술 제외, 일정은 AVAILABLE
        String fMention = seedProfileFile(empMentionOnly, 1, "COMPLETED", true, hr.id());
        String rMention = seedSourceRow(fMention, empMentionOnly, 10, "project");
        String dMention = seedDecision(rMention, "project", 0, "P-MNT", "PROJECT", projectId, "HR_CONFIRMED", null, true);
        String pMention = seedParticipation(
                empMentionOnly, projectId, LocalDate.of(2025, 1, 1), LocalDate.of(2025, 12, 31),
                null, null, false, "DIRECT", null, rMention, dMention, fMention, true
        );
        seedParticipationSkill(pMention, k8sSkill, "MENTION");

        String inferredSkill = seedSkill("Terraform-" + tag);
        seedParticipationSkill(pMention, inferredSkill, "INFERRED");

        // 3) empDirectSkill: 확정 프로필 존재, 참여 DIRECT + 기술 COLLABORATION → 수행기술 포함
        String fDirect = seedProfileFile(empDirectSkill, 1, "COMPLETED", true, hr.id());
        String rDirect = seedSourceRow(fDirect, empDirectSkill, 10, "project");
        String dDirect = seedDecision(rDirect, "project", 0, "P-DIR", "PROJECT", projectId, "HR_CONFIRMED", null, true);
        String pDirect = seedParticipation(
                empDirectSkill, projectId, LocalDate.of(2025, 1, 1), LocalDate.of(2025, 12, 31),
                null, null, false, "DIRECT", null, rDirect, dDirect, fDirect, true
        );
        seedParticipationSkill(pDirect, k8sSkill, "COLLABORATION");

        // 1. 확정 프로필 없는 직원은 AVAILABLE이 아닌 NEEDS_CONFIRMATION
        mockMvc.perform(get("/api/v1/availability/employees")
                        .param("startDate", "2026-05-01")
                        .param("endDate", "2026-06-30")
                        .param("teamId", teamId)
                        .header(HttpHeaders.AUTHORIZATION, bearer(pm)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[?(@.employeeId == '" + empNoProfile + "')].status").value("NEEDS_CONFIRMATION"))
                .andExpect(jsonPath("$.items[?(@.employeeId == '" + empNoProfile + "')].statusMessage")
                        .value("확정된 경력 프로필이 없어 확인이 필요합니다."))
                .andExpect(jsonPath("$.items[?(@.employeeId == '" + empMentionOnly + "')].status").value("AVAILABLE"))
                .andExpect(jsonPath("$.items[?(@.employeeId == '" + empDirectSkill + "')].status").value("AVAILABLE"));

        // 2. availability skillIds 필터: MENTION/INFERRED 기술은 제외되고 COLLABORATION만 매칭
        mockMvc.perform(get("/api/v1/availability/employees")
                        .param("startDate", "2026-05-01")
                        .param("endDate", "2026-06-30")
                        .param("teamId", teamId)
                        .param("skillIds", k8sSkill)
                        .header(HttpHeaders.AUTHORIZATION, bearer(pm)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalElements").value(1))
                .andExpect(jsonPath("$.items[0].employeeId").value(empDirectSkill));

        mockMvc.perform(get("/api/v1/availability/employees")
                        .param("startDate", "2026-05-01")
                        .param("endDate", "2026-06-30")
                        .param("teamId", teamId)
                        .param("skillIds", inferredSkill)
                        .header(HttpHeaders.AUTHORIZATION, bearer(pm)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalElements").value(0));

        // 3. 직원 목록 topSkills: MENTION/INFERRED 기술은 제외, COLLABORATION은 포함
        mockMvc.perform(get("/api/v1/employees")
                        .param("q", "단순언급-" + tag)
                        .param("teamId", teamId)
                        .header(HttpHeaders.AUTHORIZATION, bearer(hr)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].topSkills.length()").value(0));

        mockMvc.perform(get("/api/v1/employees")
                        .param("q", "직접수행-" + tag)
                        .param("teamId", teamId)
                        .header(HttpHeaders.AUTHORIZATION, bearer(hr)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].topSkills[0]").value("Kubernetes-" + tag));
    }

    private User createUser(Role role, String name, String employeeId) {
        return userRepository.insert(
                "emp-" + UUID.randomUUID() + "@sk.com",
                "$2a$10$dummyhashdummyhashdummyhashdummyhashdummyhashdummyha",
                name,
                role,
                employeeId
        );
    }

    private String bearer(User user) {
        return "Bearer " + accessTokenIssuer.issue(user);
    }

    private String seedTeam(String name) {
        String id = "T9" + String.format("%04d", Math.abs(UUID.randomUUID().hashCode()) % 10000);
        jdbcTemplate.update("INSERT INTO team (id, name) VALUES (?, ?)", id, name);
        return id;
    }

    private void seedEmployee(String id, String name, String currentTeamId) {
        jdbcTemplate.update(
                "INSERT INTO employee (id, display_name, current_team_id) VALUES (?, ?, ?)",
                id, name, currentTeamId
        );
    }

    private void seedOrgMembership(String empId, String teamId, boolean isCurrent, boolean isActive) {
        jdbcTemplate.update("""
                INSERT INTO organization_membership (id, employee_id, team_id, start_date, is_current, is_primary, is_active)
                VALUES (?, ?, ?, DATE '2024-01-01', ?, TRUE, ?)
                """,
                "om-" + UUID.randomUUID().toString().substring(0, 12), empId, teamId, isCurrent, isActive
        );
    }

    private void seedProfileCareer(String empId, double totalYears, double tenureYears) {
        jdbcTemplate.update(
                "INSERT INTO profile_career (employee_id, total_years, tenure_years) VALUES (?, ?, ?)",
                empId, totalYears, tenureYears
        );
    }

    private String seedJob(String name, String definition) {
        String id = "J9" + String.format("%04d", Math.abs(UUID.randomUUID().hashCode()) % 10000);
        jdbcTemplate.update("INSERT INTO job (id, name, job_definition) VALUES (?, ?, ?)", id, name, definition);
        return id;
    }

    private String ensureJobGrade(String id, String name, int sortOrder) {
        jdbcTemplate.update(
                "INSERT INTO job_grade (id, name, sort_order) VALUES (?, ?, ?) ON CONFLICT (id) DO NOTHING",
                id, name, sortOrder
        );
        return id;
    }

    private String seedSkillset(String jobId, String name, String scope) {
        String id = "SS9" + String.format("%04d", Math.abs(UUID.randomUUID().hashCode()) % 10000);
        jdbcTemplate.update(
                "INSERT INTO skillset (id, job_id, name, skillset_scope) VALUES (?, ?, ?, ?)",
                id, jobId, name, scope
        );
        return id;
    }

    private void seedEmployeeJobSkillset(
            String empId,
            String jobGradeId,
            String skillsetId,
            int level,
            int careerMonths,
            LocalDate grantedDate,
            String sourceRowId,
            String sourceFileId,
            boolean isActive
    ) {
        jdbcTemplate.update("""
                INSERT INTO employee_job_skillset (
                    id, employee_id, job_grade_id, skillset_id, level, career_months,
                    granted_date, source_row_id, source_file_id, is_active
                )
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """,
                "ejs-" + UUID.randomUUID().toString().substring(0, 12),
                empId, jobGradeId, skillsetId, level, careerMonths,
                Date.valueOf(grantedDate), sourceRowId, sourceFileId, isActive
        );
    }

    private String seedTechCategory(String category) {
        String id = "TC9" + String.format("%04d", Math.abs(UUID.randomUUID().hashCode()) % 10000);
        jdbcTemplate.update("INSERT INTO tech_category (id, category) VALUES (?, ?)", id, category);
        return id;
    }

    private String seedSkill(String name) {
        String id = "S9" + String.format("%04d", Math.abs(UUID.randomUUID().hashCode()) % 10000);
        jdbcTemplate.update("INSERT INTO skill (id, name, kind) VALUES (?, ?, '언어')", id, name);
        return id;
    }

    private String seedMemberSkill(String name, String techCategoryId) {
        String id = "MS9" + String.format("%04d", Math.abs(UUID.randomUUID().hashCode()) % 10000);
        jdbcTemplate.update(
                "INSERT INTO member_skill_catalog (id, skill_name, tech_category_id) VALUES (?, ?, ?)",
                id, name, techCategoryId
        );
        return id;
    }

    private void seedEmployeeSkill(String empId, String memberSkillId, String proficiency, boolean isActive) {
        jdbcTemplate.update(
                "INSERT INTO employee_skill (employee_id, member_skill_id, proficiency, is_active) VALUES (?, ?, ?, ?)",
                empId, memberSkillId, proficiency, isActive
        );
    }

    private String seedProject(String name) {
        String id = "P9" + String.format("%05d", Math.abs(UUID.randomUUID().hashCode()) % 100000);
        jdbcTemplate.update("""
                INSERT INTO project (id, name, business_type, project_year, contract_start_month)
                VALUES (?, ?, '구축', 2024, '2024-01')
                """, id, name);
        return id;
    }

    private String seedClient(String name) {
        String id = "C9" + String.format("%04d", Math.abs(UUID.randomUUID().hashCode()) % 10000);
        jdbcTemplate.update("INSERT INTO client (id, name) VALUES (?, ?)", id, name);
        return id;
    }

    private String seedDomain(String name) {
        String id = "D9" + String.format("%04d", Math.abs(UUID.randomUUID().hashCode()) % 10000);
        jdbcTemplate.update("INSERT INTO domain (id, name) VALUES (?, ?)", id, name);
        return id;
    }

    private void seedProjectClient(String projectId, String clientId) {
        jdbcTemplate.update(
                "INSERT INTO project_client (project_id, client_id, source, is_active) VALUES (?, ?, 'SEED', TRUE)",
                projectId, clientId
        );
    }

    private void seedProjectDomain(String projectId, String domainId) {
        jdbcTemplate.update(
                "INSERT INTO project_domain (project_id, domain_id, source, is_active) VALUES (?, ?, 'SEED', TRUE)",
                projectId, domainId
        );
    }

    private String seedRole(String name) {
        String id = "R9" + String.format("%04d", Math.abs(UUID.randomUUID().hashCode()) % 10000);
        jdbcTemplate.update("INSERT INTO role (id, name) VALUES (?, ?)", id, name);
        return id;
    }

    private String seedCertification(String name) {
        String id = "CE9" + String.format("%04d", Math.abs(UUID.randomUUID().hashCode()) % 10000);
        jdbcTemplate.update(
                "INSERT INTO certification_master (id, name, cert_type, issuer) VALUES (?, ?, '국가인증', '한국산업인력공단')",
                id, name
        );
        return id;
    }

    private String seedProfileFile(String empId, int version, String status, boolean isActive, long uploadedBy) {
        String fileId = "pf-" + UUID.randomUUID().toString().substring(0, 12);
        String sha = (UUID.randomUUID().toString() + UUID.randomUUID()).replace("-", "");
        jdbcTemplate.update("""
                INSERT INTO profile_file (
                    id, employee_id, input_kind, file_name, storage_path,
                    sha256, version, status, is_active, uploaded_by, uploaded_at
                )
                VALUES (?, ?, 'MARKDOWN', ?, ?, ?, ?, ?, ?, ?, NOW())
                """,
                fileId, empId, empId + "-v" + version + ".md",
                "profiles/" + empId + "/" + fileId + ".md", sha, version, status, isActive, uploadedBy
        );
        return fileId;
    }

    private String seedSourceRow(String fileId, String empId, int line, String section) {
        String rowId = fileId + ":" + line;
        jdbcTemplate.update("""
                INSERT INTO source_row (id, file_id, employee_id, line, section, cells)
                VALUES (?, ?, ?, ?, ?, '{}'::jsonb)
                """, rowId, fileId, empId, line, section);
        return rowId;
    }

    private String seedDecision(
            String sourceRowId,
            String sourceField,
            int fragmentIndex,
            String rawText,
            String entityType,
            String standardId,
            String status,
            String hrReason,
            boolean isLatest
    ) {
        String effectiveStatus = "HR_CONFIRMED".equals(status) ? "AUTO_CONFIRMED" : status;
        String id = "dec-" + UUID.randomUUID().toString().substring(0, 12);
        jdbcTemplate.update("""
                INSERT INTO decision_log (
                    id, source_row_id, mention_id, source_field, fragment_index,
                    raw_text, entity_type, standard_id, status, hr_reason,
                    method, confidence, is_latest
                )
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, 'JEV', 0.85, ?)
                """,
                id, sourceRowId, sourceRowId + ":" + sourceField + ":" + fragmentIndex,
                sourceField, fragmentIndex, rawText, entityType, standardId, effectiveStatus, hrReason, isLatest
        );
        return id;
    }

    private String seedParticipation(
            String empId,
            String projectId,
            LocalDate startDate,
            LocalDate endDate,
            String startMonth,
            String endMonth,
            boolean isOngoing,
            String relationType,
            String achievement,
            String sourceRowId,
            String decisionId,
            String sourceFileId,
            boolean isActive
    ) {
        String id = "part-" + UUID.randomUUID().toString().substring(0, 12);
        jdbcTemplate.update("""
                INSERT INTO participation (
                    id, employee_id, project_id, start_date, end_date, start_month, end_month,
                    is_ongoing, relation_type, achievement, source_row_id, decision_id, source_file_id, is_active
                )
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """,
                id, empId, projectId,
                startDate == null ? null : Date.valueOf(startDate),
                endDate == null ? null : Date.valueOf(endDate),
                startMonth, endMonth, isOngoing, relationType, achievement,
                sourceRowId, decisionId, sourceFileId, isActive
        );
        return id;
    }

    private void seedParticipationRole(String participationId, String roleId) {
        jdbcTemplate.update(
                "INSERT INTO participation_role (id, participation_id, role_id) VALUES (?, ?, ?)",
                "pr-" + UUID.randomUUID().toString().substring(0, 12), participationId, roleId
        );
    }

    private void seedParticipationSkill(String participationId, String skillId) {
        seedParticipationSkill(participationId, skillId, "DIRECT");
    }

    private void seedParticipationSkill(String participationId, String skillId, String relationType) {
        jdbcTemplate.update(
                "INSERT INTO participation_skill (id, participation_id, skill_id, relation_type) VALUES (?, ?, ?, ?)",
                "ps-" + UUID.randomUUID().toString().substring(0, 12), participationId, skillId, relationType
        );
    }

    private static String uniqueTag() {
        return UUID.randomUUID().toString().replace("-", "").substring(0, 8);
    }
}
