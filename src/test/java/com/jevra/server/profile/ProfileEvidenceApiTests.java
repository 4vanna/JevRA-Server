package com.jevra.server.profile;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jevra.server.TestcontainersConfiguration;
import com.jevra.server.auth.AccessTokenIssuer;
import com.jevra.server.user.Role;
import com.jevra.server.user.User;
import com.jevra.server.user.UserRepository;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

/**
 * #110 (JEV-170) API-040 원문 근거 상세 발췌 및 API-041 원본 파일 특정 행 조회 통합 테스트.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
@Transactional
class ProfileEvidenceApiTests {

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
        mockMvc.perform(get("/api/v1/evidence/ev-any"))
                .andExpect(status().isUnauthorized());
        mockMvc.perform(get("/api/v1/source-rows/sr-any"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void API_040_근거_상세는_판정_문장_또는_셀_발췌를_반환하고_역할별_스코프를_적용한다() throws Exception {
        String tag = uniqueTag();
        String teamA = seedTeam("근거팀A-" + tag);
        String teamB = seedTeam("근거팀B-" + tag);

        String leadEmp = "E_EVL_" + tag;
        String memberEmp = "E_EVM_" + tag;
        String otherEmp = "E_EVO_" + tag;

        seedEmployee(leadEmp, "근거팀장-" + tag, teamA);
        seedEmployee(memberEmp, "근거팀원-" + tag, teamA);
        seedEmployee(otherEmp, "타팀원-" + tag, teamB);
        jdbcTemplate.update("UPDATE team SET leader_employee_id = ? WHERE id = ?", leadEmp, teamA);
        seedOrgMembership(leadEmp, teamA);
        seedOrgMembership(memberEmp, teamA);
        seedOrgMembership(otherEmp, teamB);

        User hr = createUser(Role.HR, "HR-" + tag, null);
        User pm = createUser(Role.PM, "PM-" + tag, null);
        User teamLead = createUser(Role.TEAM_LEAD, "팀장-" + tag, leadEmp);
        User member = createUser(Role.EMPLOYEE, "팀원-" + tag, memberEmp);

        String memberFile = seedProfileFile(memberEmp, 1, hr.id());
        String memberRow = seedSourceRow(
                memberFile, memberEmp, 14, "project", "수행이력",
                "{\"프로젝트명\":\"차세대 플랫폼\",\"수행 역할\":\"AA\",\"사용 기술\":\"Java, Kafka\"}"
        );
        String decisionWithSentence = seedDecision(
                memberRow, "role", 0, "AA", "ROLE", "R06", "AUTO_CONFIRMED", "RULE",
                "차세대 플랫폼에서 AA 역할로 아키텍처 설계를 수행함"
        );
        String decisionWithoutSentence = seedDecision(
                memberRow, "skill", 0, "Java", "SKILL", "S001", "AUTO_CONFIRMED", "ALIAS",
                null
        );

        String otherFile = seedProfileFile(otherEmp, 1, hr.id());
        String otherRow = seedSourceRow(
                otherFile, otherEmp, 22, "project", null,
                "{\"프로젝트명\":\"타팀 프로젝트\"}"
        );
        String otherDecision = seedDecision(
                otherRow, "project", 0, "타팀 프로젝트", "PROJECT", "P0001", "AUTO_CONFIRMED", "JEV",
                "타팀 프로젝트 수행 이력"
        );

        // 1) HR & PM: evidence_sentence 우선 반환
        for (User fullUser : java.util.List.of(hr, pm)) {
            mockMvc.perform(get("/api/v1/evidence/{evidenceId}", decisionWithSentence)
                            .header(HttpHeaders.AUTHORIZATION, bearer(fullUser)))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.evidenceId").value(decisionWithSentence))
                    .andExpect(jsonPath("$.decisionId").value(decisionWithSentence))
                    .andExpect(jsonPath("$.employeeId").value(memberEmp))
                    .andExpect(jsonPath("$.method").value("RULE"))
                    .andExpect(jsonPath("$.sourceRowId").value(memberRow))
                    .andExpect(jsonPath("$.fileId").value(memberFile))
                    .andExpect(jsonPath("$.line").value(14))
                    .andExpect(jsonPath("$.section").value("project"))
                    .andExpect(jsonPath("$.subsection").value("수행이력"))
                    .andExpect(jsonPath("$.excerpt").value("차세대 플랫폼에서 AA 역할로 아키텍처 설계를 수행함"));
        }

        // 2) evidence_sentence가 없으면 cells에서 발췌 생성 (PostgreSQL JSONB는 키 순서를 정규화하므로 포함 여부 검증)
        mockMvc.perform(get("/api/v1/evidence/{evidenceId}", decisionWithoutSentence)
                        .header(HttpHeaders.AUTHORIZATION, bearer(member)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.method").value("ALIAS"))
                .andExpect(jsonPath("$.excerpt").value(org.hamcrest.Matchers.allOf(
                        org.hamcrest.Matchers.containsString("프로젝트명: 차세대 플랫폼"),
                        org.hamcrest.Matchers.containsString("수행 역할: AA"),
                        org.hamcrest.Matchers.containsString("사용 기술: Java, Kafka")
                )));

        // 2-b) PM은 evidence_sentence가 없는 decision 조회 시에도 전체 cells가 아닌 rawText만 발췌로 받는다
        mockMvc.perform(get("/api/v1/evidence/{evidenceId}", decisionWithoutSentence)
                        .header(HttpHeaders.AUTHORIZATION, bearer(pm)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.excerpt").value("Java"));

        // 3) sourceRowId 직접 전달 폴백: TEAM_LEAD는 허용, PM은 API-041과 동일하게 403 차단
        mockMvc.perform(get("/api/v1/evidence/{evidenceId}", memberRow)
                        .header(HttpHeaders.AUTHORIZATION, bearer(teamLead)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.evidenceId").value(memberRow))
                .andExpect(jsonPath("$.decisionId").isEmpty())
                .andExpect(jsonPath("$.method").value("SOURCE_ROW"))
                .andExpect(jsonPath("$.sourceRowId").value(memberRow))
                .andExpect(jsonPath("$.line").value(14));

        mockMvc.perform(get("/api/v1/evidence/{evidenceId}", memberRow)
                        .header(HttpHeaders.AUTHORIZATION, bearer(pm)))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("AUTH_FORBIDDEN"));

        // 4) 스코프 밖 접근 차단: TEAM_LEAD -> 타팀 403, EMPLOYEE -> 타인 403
        mockMvc.perform(get("/api/v1/evidence/{evidenceId}", otherDecision)
                        .header(HttpHeaders.AUTHORIZATION, bearer(teamLead)))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("AUTH_FORBIDDEN"));

        mockMvc.perform(get("/api/v1/evidence/{evidenceId}", otherDecision)
                        .header(HttpHeaders.AUTHORIZATION, bearer(member)))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("AUTH_FORBIDDEN"));

        // 5) 미존재 ID -> 404
        mockMvc.perform(get("/api/v1/evidence/{evidenceId}", "ev-missing-" + tag)
                        .header(HttpHeaders.AUTHORIZATION, bearer(hr)))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("EVIDENCE_NOT_FOUND"));
    }

    @Test
    void API_041_원본_행_조회는_HR_담당팀장_본인만_허용하고_PM_타팀_타인은_403을_반환한다() throws Exception {
        String tag = uniqueTag();
        String teamA = seedTeam("원본팀A-" + tag);
        String teamB = seedTeam("원본팀B-" + tag);

        String leadEmp = "E_SRL_" + tag;
        String memberEmp = "E_SRM_" + tag;
        String otherEmp = "E_SRO_" + tag;

        seedEmployee(leadEmp, "원본팀장-" + tag, teamA);
        seedEmployee(memberEmp, "원본팀원-" + tag, teamA);
        seedEmployee(otherEmp, "타팀원-" + tag, teamB);
        jdbcTemplate.update("UPDATE team SET leader_employee_id = ? WHERE id = ?", leadEmp, teamA);
        seedOrgMembership(leadEmp, teamA);
        seedOrgMembership(memberEmp, teamA);
        seedOrgMembership(otherEmp, teamB);

        User hr = createUser(Role.HR, "HR-" + tag, null);
        User pm = createUser(Role.PM, "PM-" + tag, null);
        User teamLead = createUser(Role.TEAM_LEAD, "팀장-" + tag, leadEmp);
        User member = createUser(Role.EMPLOYEE, "팀원-" + tag, memberEmp);

        String memberFile = seedProfileFile(memberEmp, 1, hr.id());
        String memberRow = seedSourceRow(
                memberFile, memberEmp, 31, "job_skillset", "직무표",
                "{\"직무\":\"Architect\",\"스킬셋\":\"Infra Architect\",\"스킬셋 수준\":\"Lv.5\"}"
        );
        String otherFile = seedProfileFile(otherEmp, 1, hr.id());
        String otherRow = seedSourceRow(
                otherFile, otherEmp, 9, "project", null,
                "{\"프로젝트명\":\"타팀 사업\"}"
        );

        // 1) HR, 담당 TEAM_LEAD, 본인 EMPLOYEE -> 200 + 전체 cells 반환
        for (User allowed : java.util.List.of(hr, teamLead, member)) {
            mockMvc.perform(get("/api/v1/source-rows/{sourceRowId}", memberRow)
                            .header(HttpHeaders.AUTHORIZATION, bearer(allowed)))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.sourceRowId").value(memberRow))
                    .andExpect(jsonPath("$.fileId").value(memberFile))
                    .andExpect(jsonPath("$.employeeId").value(memberEmp))
                    .andExpect(jsonPath("$.line").value(31))
                    .andExpect(jsonPath("$.section").value("job_skillset"))
                    .andExpect(jsonPath("$.subsection").value("직무표"))
                    .andExpect(jsonPath("$.cells.직무").value("Architect"))
                    .andExpect(jsonPath("$.cells.스킬셋").value("Infra Architect"));
        }

        // 2) PM -> 403
        mockMvc.perform(get("/api/v1/source-rows/{sourceRowId}", memberRow)
                        .header(HttpHeaders.AUTHORIZATION, bearer(pm)))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("AUTH_FORBIDDEN"));

        // 3) TEAM_LEAD -> 타팀 행 403, EMPLOYEE -> 타인 행 403
        mockMvc.perform(get("/api/v1/source-rows/{sourceRowId}", otherRow)
                        .header(HttpHeaders.AUTHORIZATION, bearer(teamLead)))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("AUTH_FORBIDDEN"));

        mockMvc.perform(get("/api/v1/source-rows/{sourceRowId}", otherRow)
                        .header(HttpHeaders.AUTHORIZATION, bearer(member)))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("AUTH_FORBIDDEN"));

        // 4) 미존재 sourceRowId -> 404
        mockMvc.perform(get("/api/v1/source-rows/{sourceRowId}", "sr-missing-" + tag)
                        .header(HttpHeaders.AUTHORIZATION, bearer(hr)))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("SOURCE_ROW_NOT_FOUND"));
    }

    private User createUser(Role role, String name, String employeeId) {
        return userRepository.insert(
                "ev-" + UUID.randomUUID() + "@sk.com",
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
        String id = "T8" + String.format("%04d", Math.abs(UUID.randomUUID().hashCode()) % 10000);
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

    private String seedProfileFile(String empId, int version, long uploadedBy) {
        String fileId = "pf-" + UUID.randomUUID().toString().substring(0, 12);
        String sha = (UUID.randomUUID().toString() + UUID.randomUUID()).replace("-", "");
        jdbcTemplate.update("""
                INSERT INTO profile_file (
                    id, employee_id, input_kind, file_name, storage_path,
                    sha256, version, status, is_active, uploaded_by, uploaded_at
                )
                VALUES (?, ?, 'MARKDOWN', ?, ?, ?, ?, 'COMPLETED', TRUE, ?, NOW())
                """,
                fileId, empId, empId + "-v" + version + ".md",
                "profiles/" + empId + "/" + fileId + ".md", sha, version, uploadedBy
        );
        return fileId;
    }

    private String seedSourceRow(
            String fileId,
            String empId,
            int line,
            String section,
            String subsection,
            String cellsJson
    ) {
        String rowId = fileId + ":" + line;
        jdbcTemplate.update("""
                INSERT INTO source_row (id, file_id, employee_id, line, section, subsection, cells)
                VALUES (?, ?, ?, ?, ?, ?, ?::jsonb)
                """, rowId, fileId, empId, line, section, subsection, cellsJson);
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
            String method,
            String evidenceSentence
    ) {
        String id = "dec-" + UUID.randomUUID().toString().substring(0, 12);
        jdbcTemplate.update("""
                INSERT INTO decision_log (
                    id, source_row_id, mention_id, source_field, fragment_index,
                    raw_text, entity_type, standard_id, status, method,
                    confidence, evidence_sentence, is_latest
                )
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, 0.92, ?, TRUE)
                """,
                id, sourceRowId, sourceRowId + ":" + sourceField + ":" + fragmentIndex,
                sourceField, fragmentIndex, rawText, entityType, standardId, status, method, evidenceSentence
        );
        return id;
    }

    private static String uniqueTag() {
        return UUID.randomUUID().toString().replace("-", "").substring(0, 8);
    }
}
