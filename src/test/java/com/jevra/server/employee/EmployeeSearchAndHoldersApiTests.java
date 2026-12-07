package com.jevra.server.employee;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.hasKey;
import static org.hamcrest.Matchers.not;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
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
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.transaction.annotation.Transactional;

/**
 * #143 (JEV-206) AI 에이전트용 직원 검색({@code POST /api/v1/employees/search}) 및
 * 보유자 목록({@code GET /api/v1/employees/holders}) 통합 테스트.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
@Transactional
class EmployeeSearchAndHoldersApiTests {

    @Autowired
    MockMvc mockMvc;

    @Autowired
    AccessTokenIssuer accessTokenIssuer;

    @Autowired
    UserRepository userRepository;

    @Autowired
    JdbcTemplate jdbcTemplate;

    @Test
    void 미인증_요청은_401을_반환한다() throws Exception {
        mockMvc.perform(post("/api/v1/employees/search")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{}"))
                .andExpect(status().isUnauthorized());
        mockMvc.perform(get("/api/v1/employees/holders")
                        .param("memberSkillId", "MS001"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void 검색_규칙_ID조합_sameProject_anyOf_personSkills_jobIds_unapplied를_정확히_처리한다() throws Exception {
        String tag = uniqueTag();
        User hr = createUser(Role.HR, "HR-" + tag, null);
        String teamA = seedTeam("검색팀A-" + tag);
        String teamB = seedTeam("검색팀B-" + tag);

        String emp1 = "E_" + tag + "_1";
        String emp2 = "E_" + tag + "_2";
        String empOther = "E_" + tag + "_3";
        seedEmployee(emp1, "김가-" + tag, teamA);
        seedEmployee(emp2, "이가-" + tag, teamA);
        seedEmployee(empOther, "박타팀-" + tag, teamB);
        jdbcTemplate.update("UPDATE team SET leader_employee_id = ? WHERE id = ?", emp1, teamA);
        seedOrgMembership(emp1, teamA);
        seedOrgMembership(emp2, teamA);
        seedOrgMembership(empOther, teamB);

        seedProfileCareer(emp1, 12.0, 5.0);
        seedProfileCareer(emp2, 6.0, 3.0);
        seedProfileCareer(empOther, 10.0, 4.0);

        String tc = seedTechCategory("TC-" + tag);
        String s1 = seedSkill("Java-" + tag);
        String s2 = seedSkill("Spring-" + tag);
        String s9 = seedSkill("Rust-" + tag);
        String ms1 = seedMemberSkill("JavaMS-" + tag, tc);
        String ms2 = seedMemberSkill("SpringMS-" + tag, tc);
        String msUnused = seedMemberSkill("UnusedMS-" + tag, tc);

        String rAA = seedRole("AA-" + tag);
        String rDA = seedRole("DA-" + tag);
        String c1 = seedClient("SKT-" + tag);
        String c2 = seedClient("KB-" + tag);
        String d1 = seedDomain("통신-" + tag);
        String d2 = seedDomain("금융-" + tag);

        String p1 = seedProject("P1-" + tag);
        String p2 = seedProject("P2-" + tag);
        String p3 = seedProject("P3-" + tag);
        String pNoRel = seedProject("PNoRel-" + tag);
        seedProjectClient(p1, c1);
        seedProjectDomain(p1, d1);
        seedProjectClient(p2, c2);
        seedProjectDomain(p2, d2);
        seedProjectClient(p3, c1);
        seedProjectDomain(p3, d2);

        String job1 = seedJob("Backend-" + tag);
        String job2 = seedJob("Data-" + tag);
        String grade = ensureJobGrade("G3", "Senior", 3);
        String ss1 = seedSkillset(job1, "JavaDev-" + tag);
        String ss2 = seedSkillset(job2, "DataEng-" + tag);
        String cert1 = seedCertification("CKA-" + tag);
        String cert2 = seedCertification("AWS-SAA-" + tag);

        String f1 = seedProfileFile(emp1, hr.id());
        String row1 = seedSourceRow(f1, emp1, 1);
        String dec1 = seedDecision(row1, "project", 0, "P1", p1);
        // emp1: s1 in P1(2024-01~2024-12, c1/d1, rAA), ms2 in currentSkills only, job1/ss1, cert1
        String part1 = seedParticipation(emp1, p1, LocalDate.of(2024, 1, 1), LocalDate.of(2024, 12, 31),
                null, null, false, row1, dec1, f1);
        seedParticipationRole(part1, rAA);
        seedParticipationSkill(part1, s1);
        seedEmployeeSkill(emp1, ms2, "HIGH");
        seedEmployeeJobSkillset(emp1, grade, ss1, 4, 48, row1, f1);
        seedEmployeeCertification(emp1, cert1, f1);

        String f2 = seedProfileFile(emp2, hr.id());
        String row2 = seedSourceRow(f2, emp2, 1);
        String dec2 = seedDecision(row2, "project", 0, "P2", p2);
        // emp2: s1 + s2 together in P2(2024-01~2024-12, c2/d2, rDA), plus P3 open-end (end null), job2/ss2, cert2
        String part2 = seedParticipation(emp2, p2, LocalDate.of(2024, 1, 1), LocalDate.of(2024, 12, 31),
                null, null, false, row2, dec2, f2);
        seedParticipationRole(part2, rDA);
        seedParticipationSkill(part2, s1);
        seedParticipationSkill(part2, s2);
        String part2Open = seedParticipation(emp2, p3, LocalDate.of(2026, 6, 1), null,
                null, null, false, row2, dec2, f2);
        seedParticipationRole(part2Open, rAA);
        seedEmployeeSkill(emp2, ms1, "MEDIUM");
        seedEmployeeJobSkillset(emp2, grade, ss2, 3, 24, row2, f2);
        seedEmployeeCertification(emp2, cert2, f2);

        String f3 = seedProfileFile(empOther, hr.id());
        String row3 = seedSourceRow(f3, empOther, 1);
        String dec3 = seedDecision(row3, "project", 0, "P1", p1);
        // empOther (팀B): s1 + s2 together in P1
        String part3 = seedParticipation(empOther, p1, LocalDate.of(2024, 1, 1), LocalDate.of(2024, 12, 31),
                null, null, false, row3, dec3, f3);
        seedParticipationRole(part3, rAA);
        seedParticipationSkill(part3, s1);
        seedParticipationSkill(part3, s2);

        String hrToken = bearer(hr);
        User teamLead = createUser(Role.TEAM_LEAD, "팀장-" + tag, emp1);
        User employee = createUser(Role.EMPLOYEE, "팀원-" + tag, emp2);

        // 1) skillIds AND (currentSkills.memberSkillId ∪ participation.skills): 사번 순
        assertThat(searchIds(hrToken, """
                {"filters": {"skillIds": ["%s", "%s"]}}
                """.formatted(s1, ms2)))
                .containsExactly(emp1);

        assertThat(searchIds(hrToken, """
                {"filters": {"skillIds": ["%s", "%s"]}}
                """.formatted(s1, s2)))
                .containsExactly(emp2, empOther);

        // 2) skillIds AND 둘 다 가진 사람 없음 → 200, items: []
        assertThat(searchIds(hrToken, """
                {"filters": {"skillIds": ["%s", "%s"]}}
                """.formatted(s1, s9)))
                .isEmpty();

        // 3) sameProject: true → 보유기술(ms2) 제외, 프로젝트 기술(s1+s2)만 포함
        assertThat(searchIds(hrToken, """
                {"filters": {"skillIds": ["%s", "%s"], "sameProject": true}}
                """.formatted(s1, ms2)))
                .isEmpty();

        assertThat(searchIds(hrToken, """
                {"filters": {"skillIds": ["%s", "%s"], "sameProject": true}}
                """.formatted(s1, s2)))
                .containsExactly(emp2, empOther);

        // 4) anyOf (OR inside group) & skillIds + anyOf (AND across)
        assertThat(searchIds(hrToken, """
                {"filters": {"anyOf": [{"projectIds": ["%s", "P_NONE"]}]}}
                """.formatted(p1)))
                .containsExactly(emp1, empOther);

        assertThat(searchIds(hrToken, """
                {"filters": {"skillIds": ["%s"], "anyOf": [{"projectIds": ["%s"]}]}}
                """.formatted(s9, p1)))
                .isEmpty();

        // 5) personSkills (그룹 내 OR, 그룹 간 AND — S/MS 혼용 가능) + roleIds (OR)
        assertThat(searchIds(hrToken, """
                {"filters": {"personSkills": [["%s", "%s"], ["%s", "%s"]], "roleIds": ["%s", "%s"]}}
                """.formatted(s1, s9, s2, ms2, rAA, rDA)))
                .containsExactly(emp1, emp2, empOther);

        // 6) memberSkillIds (OR)
        assertThat(searchIds(hrToken, """
                {"filters": {"memberSkillIds": ["%s", "%s"]}}
                """.formatted(ms2, msUnused)))
                .containsExactly(emp1);

        // 7) jobIds / skillsetIds 지원 (unapplied에 없어야 함)
        mockMvc.perform(post("/api/v1/employees/search")
                        .header(HttpHeaders.AUTHORIZATION, hrToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"filters": {"jobIds": ["%s"], "skillsetIds": ["%s"]}}
                                """.formatted(job1, ss1)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items.length()").value(1))
                .andExpect(jsonPath("$.items[0].employeeId").value(emp1))
                .andExpect(jsonPath("$.items[0].participations[0].clients[0].clientId").value(c1))
                .andExpect(jsonPath("$.items[0].participations[0].domains[0].domainId").value(d1))
                .andExpect(jsonPath("$.applied.filters.jobIds[0]").value(job1))
                .andExpect(jsonPath("$.unapplied.length()").value(0));

        // 7-1) certificationIds (OR) 지원
        mockMvc.perform(post("/api/v1/employees/search")
                        .header(HttpHeaders.AUTHORIZATION, hrToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"filters": {"certificationIds": ["%s"]}}
                                """.formatted(cert1)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items.length()").value(1))
                .andExpect(jsonPath("$.items[0].employeeId").value(emp1))
                .andExpect(jsonPath("$.applied.filters.certificationIds[0]").value(cert1))
                .andExpect(jsonPath("$.unapplied.length()").value(0));

        assertThat(searchIds(hrToken, """
                {"filters": {"certificationIds": ["%s", "%s"]}}
                """.formatted(cert1, cert2)))
                .containsExactly(emp1, emp2);

        // 7-2) teamIds (OR) 지원 + TEAM_LEAD 권한 범위 교집합
        mockMvc.perform(post("/api/v1/employees/search")
                        .header(HttpHeaders.AUTHORIZATION, hrToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"filters": {"teamIds": ["%s"]}}
                                """.formatted(teamA)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items.length()").value(2))
                .andExpect(jsonPath("$.applied.filters.teamIds[0]").value(teamA))
                .andExpect(jsonPath("$.unapplied.length()").value(0));

        assertThat(searchIds(hrToken, """
                {"filters": {"teamIds": ["%s"]}}
                """.formatted(teamB)))
                .containsExactly(empOther);

        assertThat(searchIds(hrToken, """
                {"filters": {"teamIds": ["%s", "%s"]}}
                """.formatted(teamA, teamB)))
                .containsExactly(emp1, emp2, empOther);

        assertThat(searchIds(bearer(teamLead), """
                {"filters": {"teamIds": ["%s"]}}
                """.formatted(teamB)))
                .isEmpty();

        // 8) 모르는 칸 → 400이 아니라 200 + unapplied
        mockMvc.perform(post("/api/v1/employees/search")
                        .header(HttpHeaders.AUTHORIZATION, hrToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"filters": {"jobIds": ["%s"], "unknownFilter": ["X"], "futureFlag": true}}
                                """.formatted(job1)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items.length()").value(1))
                .andExpect(jsonPath("$.applied.filters", not(hasKey("unknownFilter"))))
                .andExpect(jsonPath("$.unapplied[0].field").value("unknownFilter"))
                .andExpect(jsonPath("$.unapplied[0].reason").value("UNSUPPORTED"))
                .andExpect(jsonPath("$.unapplied[1].field").value("futureFlag"))
                .andExpect(jsonPath("$.unapplied[1].reason").value("UNSUPPORTED"));

        // 9) projectStatus: ended 경계 (종료 2024-12: askedAt 2025-01-01 포함 / 2024-12-01 제외)
        assertThat(searchIds(hrToken, """
                {"askedAt": "2025-01-01", "filters": {"projectStatus": "ended", "skillIds": ["%s"]}}
                """.formatted(s1)))
                .containsExactly(emp1, emp2, empOther);

        assertThat(searchIds(hrToken, """
                {"askedAt": "2024-12-01", "filters": {"projectStatus": "ended", "skillIds": ["%s"]}}
                """.formatted(s1)))
                .isEmpty();

        // 10) projectStatus: ended로 좁혀도 응답 items[].participations는 원본 전체 유지 (emp2는 2건)
        mockMvc.perform(post("/api/v1/employees/search")
                        .header(HttpHeaders.AUTHORIZATION, hrToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"askedAt": "2025-01-01", "filters": {"projectStatus": "ended"}, "target": {"employeeName": "%s"}}
                                """.formatted(emp2.toLowerCase())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items.length()").value(1))
                .andExpect(jsonPath("$.items[0].participations.length()").value(2));

        // 11) 종료일 없는 프로젝트 참여자(emp2)는 ongoing에 포함되고, availability 2027-01에서 제외
        assertThat(searchIds(hrToken, """
                {"askedAt": "2026-12-07", "filters": {"projectStatus": "ongoing", "skillIds": ["%s"]}}
                """.formatted(ms1)))
                .containsExactly(emp2);

        assertThat(searchIds(hrToken, """
                {"filters": {"availability": {"from": "2027-01", "to": "2027-01"}, "skillIds": ["%s"]}}
                """.formatted(s1)))
                .containsExactly(emp1, empOther);

        // 12) similarToProjectId: P1(c1/d1)과 고객사 c1을 공유하는 P3 보유 emp2도 포함, 관계 없는 프로젝트는 400
        assertThat(searchIds(hrToken, """
                {"filters": {"personSkills": [["%s", "%s"]]}, "target": {"similarToProjectId": "%s"}}
                """.formatted(s1, ms1, p1)))
                .containsExactly(emp1, emp2, empOther);

        mockMvc.perform(post("/api/v1/employees/search")
                        .header(HttpHeaders.AUTHORIZATION, hrToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"target": {"similarToProjectId": "%s"}}
                                """.formatted(pNoRel)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("CLIENT_VALIDATION_ERROR"))
                .andExpect(jsonPath("$.field").value("target.similarToProjectId"));

        // 13) 권한 범위: TEAM_LEAD는 팀A만(empOther 제외), EMPLOYEE는 본인만
        assertThat(searchIds(bearer(teamLead), """
                {"filters": {"skillIds": ["%s"]}}
                """.formatted(s1)))
                .containsExactly(emp1, emp2);

        assertThat(searchIds(bearer(employee), """
                {"filters": {"skillIds": ["%s", "%s"]}}
                """.formatted(s1, s2)))
                .containsExactly(emp2);

        // 14) myTeam: 팀 없는 HR은 400 NO_TEAM, 팀 있는 PM/TEAM_LEAD는 소속 팀만
        mockMvc.perform(post("/api/v1/employees/search")
                        .header(HttpHeaders.AUTHORIZATION, hrToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"filters\": {\"myTeam\": true}}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("NO_TEAM"));

        String pmInTeamAToken = "Bearer " + accessTokenIssuer.issue(
                new User(99999L, "pm-" + tag + "@sk.com", null, "PM-" + tag, Role.PM, emp1)
        );
        assertThat(searchIds(pmInTeamAToken, "{\"filters\": {\"myTeam\": true}}"))
                .containsExactly(emp1, emp2);

        // 15) min/maxCareerYears 경계 포함
        assertThat(searchIds(hrToken, """
                {"filters": {"skillIds": ["%s"], "minCareerYears": 10, "maxCareerYears": 12}}
                """.formatted(s1)))
                .containsExactly(emp1, empOther);
    }

    @Test
    void availability_확인_불가_인원은_제외하고_notes에_건수를_기록한다() throws Exception {
        String tag = uniqueTag();
        User hr = createUser(Role.HR, "HR-" + tag, null);
        String team = seedTeam("가용노트팀-" + tag);

        String leadEmp = "E_AVN_" + tag + "_1";
        String noPartEmp = "E_AVN_" + tag + "_2";
        String noStartEmp = "E_AVN_" + tag + "_3";
        seedEmployee(leadEmp, "가용팀장-" + tag, team);
        seedEmployee(noPartEmp, "이력없음-" + tag, team);
        seedEmployee(noStartEmp, "시작일없음-" + tag, team);
        jdbcTemplate.update("UPDATE team SET leader_employee_id = ? WHERE id = ?", leadEmp, team);
        seedOrgMembership(leadEmp, team);
        seedOrgMembership(noPartEmp, team);
        seedOrgMembership(noStartEmp, team);

        String p1 = seedProject("PAV-" + tag);
        String f1 = seedProfileFile(leadEmp, hr.id());
        String r1 = seedSourceRow(f1, leadEmp, 1);
        String d1 = seedDecision(r1, "project", 0, "PAV", p1);
        seedParticipation(leadEmp, p1, LocalDate.of(2024, 1, 1), LocalDate.of(2024, 6, 30),
                null, null, false, r1, d1, f1);

        String f3 = seedProfileFile(noStartEmp, hr.id());
        String r3 = seedSourceRow(f3, noStartEmp, 1);
        String d3 = seedDecision(r3, "project", 0, "PAV", p1);
        seedParticipation(noStartEmp, p1, null, LocalDate.of(2024, 6, 30),
                null, null, false, r3, d3, f3);

        User teamLead = createUser(Role.TEAM_LEAD, "TL-" + tag, leadEmp);

        mockMvc.perform(post("/api/v1/employees/search")
                        .header(HttpHeaders.AUTHORIZATION, bearer(teamLead))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"filters": {"availability": {"from": "2025-01", "to": "2025-03"}}}
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items.length()").value(1))
                .andExpect(jsonPath("$.items[0].employeeId").value(leadEmp))
                .andExpect(jsonPath("$.notes", hasItem("투입 가능 여부를 확인할 수 없는 2명을 제외했습니다.")));
    }

    @Test
    void 잘못된_검색_조건_값은_400과_필드명을_반환한다() throws Exception {
        String tag = uniqueTag();
        String hrToken = bearer(createUser(Role.HR, "HR-" + tag, null));

        List<String> invalidBodies = List.of(
                "{\"askedAt\": \"2025-13-01\"}",
                "{\"filters\": {\"skillIds\": []}}",
                "{\"filters\": {\"skillIds\": [\" \"]}}",
                "{\"filters\": {\"skillIds\": \"S001\"}}",
                "{\"filters\": {\"certificationIds\": []}}",
                "{\"filters\": {\"teamIds\": []}}",
                "{\"filters\": {\"period\": {\"from\": \"2025-05\", \"to\": \"2025-01\"}}}",
                "{\"filters\": {\"availability\": {\"from\": \"2025-13\", \"to\": \"2026-01\"}}}",
                "{\"filters\": {\"minCareerYears\": -1}}",
                "{\"filters\": {\"minCareerYears\": true}}",
                "{\"filters\": {\"minCareerYears\": 10, \"maxCareerYears\": 5}}",
                "{\"filters\": {\"careerScope\": \"role\"}}",
                "{\"filters\": {\"projectStatus\": \"planned\"}}",
                "{\"filters\": {\"sameProject\": \"yes\"}}",
                "{\"filters\": {\"myTeam\": 1}}",
                "{\"filters\": {\"anyOf\": [{\"jobIds\": [\"J01\"]}]}}",
                "{\"filters\": {\"personSkills\": [[]]}}",
                "{\"target\": {\"employeeName\": \"  \"}}",
                "{\"target\": {\"similarToProjectId\": \"P_NOT_EXIST_" + tag + "\"}}"
        );

        for (String body : invalidBodies) {
            mockMvc.perform(post("/api/v1/employees/search")
                            .header(HttpHeaders.AUTHORIZATION, hrToken)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(body))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.code").value("CLIENT_VALIDATION_ERROR"))
                    .andExpect(jsonPath("$.field").isNotEmpty())
                    .andExpect(jsonPath("$.detail", containsString(":")));
        }

        // AI query.py가 경력 조건마다 기본 전송하는 careerScope="total"은 unapplied가 아닌 applied로 수락
        mockMvc.perform(post("/api/v1/employees/search")
                        .header(HttpHeaders.AUTHORIZATION, hrToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"filters\": {\"minCareerYears\": 1000, \"careerScope\": \"total\"}}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.applied.filters.careerScope").value("total"))
                .andExpect(jsonPath("$.unapplied.length()").value(0));
    }

    @Test
    void holders_API는_보유기술과_스킬셋_조회_null생략_권한범위_익명화_XOR검증을_수행한다() throws Exception {
        String tag = uniqueTag();
        User hr = createUser(Role.HR, "HR-" + tag, null);
        String teamA = seedTeam("보유팀A-" + tag);
        String teamB = seedTeam("보유팀B-" + tag);

        String emp1 = "E_H_" + tag + "_1";
        String emp2 = "E_H_" + tag + "_2";
        String emp3 = "E_H_" + tag + "_3";
        String emp4 = "E_H_" + tag + "_4";
        String emp5 = "E_H_" + tag + "_5";
        seedEmployee(emp1, "보유1-" + tag, teamA);
        seedEmployee(emp2, "보유2-" + tag, teamA);
        seedEmployee(emp3, "보유3-" + tag, teamB);
        seedEmployee(emp4, "보유4-" + tag, teamB);
        seedEmployee(emp5, "보유5-" + tag, teamB);
        jdbcTemplate.update("UPDATE team SET leader_employee_id = ? WHERE id = ?", emp1, teamA);
        seedOrgMembership(emp1, teamA);
        seedOrgMembership(emp2, teamA);
        seedOrgMembership(emp3, teamB);
        seedOrgMembership(emp4, teamB);
        seedOrgMembership(emp5, teamB);

        seedProfileCareer(emp1, 12.0, 5.0);
        // emp2: profile_career 없음 (careerYears 생략되어야 함)
        seedProfileCareer(emp3, 17.3, 9.0);
        // emp4: 타 팀, profile_career 없음 → 익명 비교군에서 제외
        seedProfileCareer(emp5, 8.6, 4.0);

        String tc = seedTechCategory("HTC-" + tag);
        String ms = seedMemberSkill("HMS-" + tag, tc);
        seedEmployeeSkill(emp1, ms, "HIGH");
        seedEmployeeSkill(emp2, ms, null); // proficiency null → level 생략
        seedEmployeeSkill(emp3, ms, "LOW");
        seedEmployeeSkill(emp4, ms, "HIGH"); // 타 팀 경력 없음 → 익명 제외
        seedEmployeeSkill(emp5, ms, null);   // 타 팀 숙련도 없음 → 익명 제외

        String job = seedJob("HJob-" + tag);
        String g3 = ensureJobGrade("G3", "Senior", 3);
        String g4 = ensureJobGrade("G4", "Expert", 4);
        String ss = seedSkillset(job, "HSS-" + tag);
        String f1 = seedProfileFile(emp1, hr.id());
        String r1 = seedSourceRow(f1, emp1, 1);
        seedEmployeeJobSkillset(emp1, g3, ss, 2, 24, r1, f1);
        seedEmployeeJobSkillset(emp1, g4, ss, 4, 72, r1, f1); // 중복 활성 행 → 최고 level(4) 1건만

        String f2 = seedProfileFile(emp2, hr.id());
        String r2 = seedSourceRow(f2, emp2, 1);
        seedEmployeeJobSkillset(emp2, g3, ss, 3, null, r2, f2); // careerMonths null → 생략

        String f3 = seedProfileFile(emp3, hr.id());
        String r3 = seedSourceRow(f3, emp3, 1);
        seedEmployeeJobSkillset(emp3, g4, ss, 2, 29, r3, f3); // 29개월 → 익명 2년

        String f4 = seedProfileFile(emp4, hr.id());
        String r4 = seedSourceRow(f4, emp4, 1);
        seedEmployeeJobSkillset(emp4, g3, ss, 3, null, r4, f4); // 타 팀 careerMonths 없음 → 익명 제외

        String f5 = seedProfileFile(emp5, hr.id());
        String r5 = seedSourceRow(f5, emp5, 1);
        seedEmployeeJobSkillset(emp5, g3, ss, 5, 30, r5, f5); // 30개월 → 익명 3년

        String hrToken = bearer(hr);
        String teamLeadToken = bearer(createUser(Role.TEAM_LEAD, "HTL-" + tag, emp1));

        // 1) memberSkillId 조회 (HR: 5명, name 포함, emp2는 careerYears·level 키 생략, years 키 없음)
        mockMvc.perform(get("/api/v1/employees/holders")
                        .param("memberSkillId", ms)
                        .header(HttpHeaders.AUTHORIZATION, hrToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.memberSkillId").value(ms))
                .andExpect(jsonPath("$", not(hasKey("skillsetId"))))
                .andExpect(jsonPath("$.items.length()").value(5))
                .andExpect(jsonPath("$.items[0].employeeId").value(emp1))
                .andExpect(jsonPath("$.items[0].name").value("보유1-" + tag))
                .andExpect(jsonPath("$.items[0].careerYears").value(12.0))
                .andExpect(jsonPath("$.items[0].level").value(3))
                .andExpect(jsonPath("$.items[0]", not(hasKey("careerMonths"))))
                .andExpect(jsonPath("$.items[0]", not(hasKey("jobGradeId"))))
                .andExpect(jsonPath("$.items[0]", not(hasKey("years"))))
                .andExpect(jsonPath("$.items[1].employeeId").value(emp2))
                .andExpect(jsonPath("$.items[1].name").value("보유2-" + tag))
                .andExpect(jsonPath("$.items[1]", not(hasKey("careerYears"))))
                .andExpect(jsonPath("$.items[1]", not(hasKey("level"))))
                .andExpect(jsonPath("$.items[2].employeeId").value(emp3))
                .andExpect(jsonPath("$.items[2].name").value("보유3-" + tag))
                .andExpect(jsonPath("$.items[2].level").value(1));

        // 2) TEAM_LEAD memberSkillId: 범위 안 2명(emp1·emp2) + 타 팀 익명 1명(emp3: {years: 17, level: 1}), emp4·emp5 제외
        String tlMemberJson = mockMvc.perform(get("/api/v1/employees/holders")
                        .param("memberSkillId", ms)
                        .header(HttpHeaders.AUTHORIZATION, teamLeadToken))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        assertThat(tlMemberJson).doesNotContain(emp3, "보유3-", emp4, "보유4-", emp5, "보유5-");
        List<Map<String, Object>> tlMemberItems = JsonPath.read(tlMemberJson, "$.items");
        assertThat(tlMemberItems).hasSize(3);
        assertThat(tlMemberItems.stream().filter(m -> m.containsKey("employeeId")).toList())
                .extracting(m -> m.get("employeeId"))
                .containsExactlyInAnyOrder(emp1, emp2);
        List<Map<String, Object>> tlMemberAnon = tlMemberItems.stream()
                .filter(m -> !m.containsKey("employeeId")).toList();
        assertThat(tlMemberAnon).singleElement().satisfies(anon -> {
            assertThat(anon.keySet()).containsExactlyInAnyOrder("years", "level");
            assertThat(anon.get("years")).isEqualTo(17);
            assertThat(anon.get("level")).isEqualTo(1);
        });

        // 3) skillsetId 조회 (HR: 5명, 중복 제거 emp1 level=4/careerMonths=72/jobGradeId=G4, emp2 careerMonths 생략)
        mockMvc.perform(get("/api/v1/employees/holders")
                        .param("skillsetId", ss)
                        .header(HttpHeaders.AUTHORIZATION, hrToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.skillsetId").value(ss))
                .andExpect(jsonPath("$", not(hasKey("memberSkillId"))))
                .andExpect(jsonPath("$.items.length()").value(5))
                .andExpect(jsonPath("$.items[0].employeeId").value(emp1))
                .andExpect(jsonPath("$.items[0].name").value("보유1-" + tag))
                .andExpect(jsonPath("$.items[0].careerYears").value(12.0))
                .andExpect(jsonPath("$.items[0].level").value(4))
                .andExpect(jsonPath("$.items[0].careerMonths").value(72))
                .andExpect(jsonPath("$.items[0].jobGradeId").value(g4))
                .andExpect(jsonPath("$.items[0]", not(hasKey("years"))))
                .andExpect(jsonPath("$.items[1].employeeId").value(emp2))
                .andExpect(jsonPath("$.items[1].name").value("보유2-" + tag))
                .andExpect(jsonPath("$.items[1].level").value(3))
                .andExpect(jsonPath("$.items[1].jobGradeId").value(g3))
                .andExpect(jsonPath("$.items[1]", not(hasKey("careerMonths"))));

        // 4) TEAM_LEAD skillsetId: 범위 안 2명 + 타 팀 익명 2명({years: 2, level: 2}, {years: 3, level: 5}), emp4 제외 + 셔플
        var orders = new HashSet<List<String>>();
        for (int i = 0; i < 20; i++) {
            String json = mockMvc.perform(get("/api/v1/employees/holders")
                            .param("skillsetId", ss)
                            .header(HttpHeaders.AUTHORIZATION, teamLeadToken))
                    .andExpect(status().isOk())
                    .andReturn().getResponse().getContentAsString();
            assertThat(json).doesNotContain(emp3, "보유3-", emp4, "보유4-", emp5, "보유5-");
            List<Map<String, Object>> items = JsonPath.read(json, "$.items");
            assertThat(items).hasSize(4);
            if (i == 0) {
                assertThat(items.stream().filter(m -> m.containsKey("employeeId")).toList())
                        .extracting(m -> m.get("jobGradeId"))
                        .containsExactlyInAnyOrder(g4, g3);
                List<Map<String, Object>> anon = items.stream()
                        .filter(m -> !m.containsKey("employeeId")).toList();
                assertThat(anon).containsExactlyInAnyOrder(
                        Map.of("years", 2, "level", 2),
                        Map.of("years", 3, "level", 5));
            }
            orders.add(items.stream()
                    .map(m -> m.containsKey("employeeId") ? String.valueOf(m.get("employeeId"))
                            : "anon:" + m.get("years") + ":" + m.get("level"))
                    .toList());
        }
        assertThat(orders).as("익명 항목이 포함되면 순서로 사람을 짐작할 수 없게 셔플한다").hasSizeGreaterThan(1);

        // 5) 보유자 0명 → 200 + items: []
        mockMvc.perform(get("/api/v1/employees/holders")
                        .param("memberSkillId", "MS_NONE_" + tag)
                        .header(HttpHeaders.AUTHORIZATION, hrToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.memberSkillId").value("MS_NONE_" + tag))
                .andExpect(jsonPath("$.items.length()").value(0));

        // 6) 둘 다 없음 / 둘 다 있음 / 공백 → 400
        mockMvc.perform(get("/api/v1/employees/holders")
                        .header(HttpHeaders.AUTHORIZATION, hrToken))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("CLIENT_VALIDATION_ERROR"));

        mockMvc.perform(get("/api/v1/employees/holders")
                        .param("memberSkillId", ms)
                        .param("skillsetId", ss)
                        .header(HttpHeaders.AUTHORIZATION, hrToken))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("CLIENT_VALIDATION_ERROR"));

        mockMvc.perform(get("/api/v1/employees/holders")
                        .param("memberSkillId", "  ")
                        .header(HttpHeaders.AUTHORIZATION, hrToken))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("CLIENT_VALIDATION_ERROR"));
    }

    private List<String> searchIds(String authorization, String body) throws Exception {
        MvcResult result = mockMvc.perform(post("/api/v1/employees/search")
                        .header(HttpHeaders.AUTHORIZATION, authorization)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isOk())
                .andReturn();
        return JsonPath.read(result.getResponse().getContentAsString(), "$.items[*].employeeId");
    }

    private User createUser(Role role, String name, String employeeId) {
        return userRepository.insert(
                "search-" + UUID.randomUUID() + "@sk.com",
                "$2a$10$dummyhashdummyhashdummyhashdummyhashdummyhashdummyha",
                name,
                role,
                employeeId
        );
    }

    private String bearer(User user) {
        return "Bearer " + accessTokenIssuer.issue(user);
    }

    private static final java.util.concurrent.atomic.AtomicInteger SEQ = new java.util.concurrent.atomic.AtomicInteger(80000);

    private static String nextNum() {
        return String.valueOf(SEQ.incrementAndGet());
    }

    private String seedTeam(String name) {
        String id = "T" + nextNum();
        jdbcTemplate.update("INSERT INTO team (id, name) VALUES (?, ?)", id, name);
        return id;
    }

    private void seedEmployee(String id, String name, String currentTeamId) {
        jdbcTemplate.update(
                "INSERT INTO employee (id, display_name, current_team_id) VALUES (?, ?, ?)",
                id, name, currentTeamId
        );
    }

    private void seedOrgMembership(String empId, String teamId) {
        jdbcTemplate.update("""
                INSERT INTO organization_membership (id, employee_id, team_id, start_date, is_current, is_primary, is_active)
                VALUES (?, ?, ?, DATE '2024-01-01', TRUE, TRUE, TRUE)
                """,
                "om-" + UUID.randomUUID().toString().substring(0, 12), empId, teamId
        );
    }

    private void seedProfileCareer(String empId, double totalYears, double tenureYears) {
        jdbcTemplate.update(
                "INSERT INTO profile_career (employee_id, total_years, tenure_years) VALUES (?, ?, ?)",
                empId, totalYears, tenureYears
        );
    }

    private String seedTechCategory(String category) {
        String id = "TC" + nextNum();
        jdbcTemplate.update("INSERT INTO tech_category (id, category) VALUES (?, ?)", id, category);
        return id;
    }

    private String seedSkill(String name) {
        String id = "S" + nextNum();
        jdbcTemplate.update("INSERT INTO skill (id, name, kind) VALUES (?, ?, '언어')", id, name);
        return id;
    }

    private String seedMemberSkill(String name, String techCategoryId) {
        String id = "MS" + nextNum();
        jdbcTemplate.update(
                "INSERT INTO member_skill_catalog (id, skill_name, tech_category_id) VALUES (?, ?, ?)",
                id, name, techCategoryId
        );
        return id;
    }

    private void seedEmployeeSkill(String empId, String memberSkillId, String proficiency) {
        jdbcTemplate.update(
                "INSERT INTO employee_skill (employee_id, member_skill_id, proficiency, is_active) VALUES (?, ?, ?, TRUE)",
                empId, memberSkillId, proficiency
        );
    }

    private String seedJob(String name) {
        String id = "J" + nextNum();
        jdbcTemplate.update("INSERT INTO job (id, name, job_definition) VALUES (?, ?, '정의')", id, name);
        return id;
    }

    private String ensureJobGrade(String id, String name, int sortOrder) {
        jdbcTemplate.update(
                "INSERT INTO job_grade (id, name, sort_order) VALUES (?, ?, ?) ON CONFLICT (id) DO NOTHING",
                id, name, sortOrder
        );
        return id;
    }

    private String seedSkillset(String jobId, String name) {
        String id = "SS" + nextNum();
        jdbcTemplate.update(
                "INSERT INTO skillset (id, job_id, name, skillset_scope) VALUES (?, ?, ?, '범위')",
                id, jobId, name
        );
        return id;
    }

    private void seedEmployeeJobSkillset(
            String empId,
            String jobGradeId,
            String skillsetId,
            int level,
            Integer careerMonths,
            String sourceRowId,
            String sourceFileId
    ) {
        jdbcTemplate.update("""
                INSERT INTO employee_job_skillset (
                    id, employee_id, job_grade_id, skillset_id, level, career_months,
                    source_row_id, source_file_id, is_active
                )
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, TRUE)
                """,
                "ejs-" + UUID.randomUUID().toString().substring(0, 12),
                empId, jobGradeId, skillsetId, level, careerMonths, sourceRowId, sourceFileId
        );
    }

    private String seedCertification(String name) {
        String id = "CE" + nextNum();
        jdbcTemplate.update(
                "INSERT INTO certification_master (id, name, cert_type, issuer) VALUES (?, ?, '국제인증', 'Issuer')",
                id, name
        );
        return id;
    }

    private void seedEmployeeCertification(String empId, String certificationId, String sourceFileId) {
        jdbcTemplate.update("""
                INSERT INTO employee_certification (
                    id, employee_id, certification_id, acquired_date, source_file_id, is_active
                )
                VALUES (?, ?, ?, DATE '2024-03-01', ?, TRUE)
                """,
                "ec-" + UUID.randomUUID().toString().substring(0, 12),
                empId, certificationId, sourceFileId
        );
    }

    private String seedProject(String name) {
        String id = "P" + nextNum();
        jdbcTemplate.update("""
                INSERT INTO project (id, name, business_type, project_year, contract_start_month)
                VALUES (?, ?, '구축', 2024, '2024-01')
                """, id, name);
        return id;
    }

    private String seedClient(String name) {
        String id = "C" + nextNum();
        jdbcTemplate.update("INSERT INTO client (id, name) VALUES (?, ?)", id, name);
        return id;
    }

    private String seedDomain(String name) {
        String id = "D" + nextNum();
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
        String id = "R" + nextNum();
        jdbcTemplate.update("INSERT INTO role (id, name) VALUES (?, ?)", id, name);
        return id;
    }

    private String seedProfileFile(String empId, long uploadedBy) {
        String fileId = "pf-" + UUID.randomUUID().toString().substring(0, 12);
        String sha = (UUID.randomUUID().toString() + UUID.randomUUID()).replace("-", "");
        jdbcTemplate.update("""
                INSERT INTO profile_file (
                    id, employee_id, input_kind, file_name, storage_path,
                    sha256, version, status, is_active, uploaded_by, uploaded_at
                )
                VALUES (?, ?, 'MARKDOWN', ?, ?, ?, 1, 'COMPLETED', TRUE, ?, NOW())
                """,
                fileId, empId, empId + ".md", "profiles/" + empId + "/" + fileId + ".md", sha, uploadedBy
        );
        return fileId;
    }

    private String seedSourceRow(String fileId, String empId, int line) {
        String rowId = fileId + ":" + line;
        jdbcTemplate.update("""
                INSERT INTO source_row (id, file_id, employee_id, line, section, cells)
                VALUES (?, ?, ?, ?, 'project', '{}'::jsonb)
                """, rowId, fileId, empId, line);
        return rowId;
    }

    private String seedDecision(String sourceRowId, String field, int index, String raw, String standardId) {
        String id = "dec-" + UUID.randomUUID().toString().substring(0, 12);
        jdbcTemplate.update("""
                INSERT INTO decision_log (
                    id, source_row_id, mention_id, source_field, fragment_index,
                    raw_text, entity_type, standard_id, status, method, confidence, is_latest
                )
                VALUES (?, ?, ?, ?, ?, ?, 'PROJECT', ?, 'AUTO_CONFIRMED', 'JEV', 0.9, TRUE)
                """,
                id, sourceRowId, sourceRowId + ":" + field + ":" + index, field, index, raw, standardId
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
            String sourceRowId,
            String decisionId,
            String sourceFileId
    ) {
        String id = "part-" + UUID.randomUUID().toString().substring(0, 12);
        jdbcTemplate.update("""
                INSERT INTO participation (
                    id, employee_id, project_id, start_date, end_date, start_month, end_month,
                    is_ongoing, relation_type, source_row_id, decision_id, source_file_id, is_active
                )
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, 'DIRECT', ?, ?, ?, TRUE)
                """,
                id, empId, projectId,
                startDate == null ? null : Date.valueOf(startDate),
                endDate == null ? null : Date.valueOf(endDate),
                startMonth, endMonth, isOngoing, sourceRowId, decisionId, sourceFileId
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
        jdbcTemplate.update(
                "INSERT INTO participation_skill (id, participation_id, skill_id, relation_type) VALUES (?, ?, ?, 'DIRECT')",
                "ps-" + UUID.randomUUID().toString().substring(0, 12), participationId, skillId
        );
    }

    private static String uniqueTag() {
        return UUID.randomUUID().toString().replace("-", "").substring(0, 8);
    }
}
