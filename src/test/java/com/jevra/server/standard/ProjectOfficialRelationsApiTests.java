package com.jevra.server.standard;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.doNothing;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jevra.server.TestcontainersConfiguration;
import com.jevra.server.auth.AccessTokenIssuer;
import com.jevra.server.review.ConfirmedCareerHook;
import com.jevra.server.user.Role;
import com.jevra.server.user.User;
import com.jevra.server.user.UserRepository;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

/**
 * #108 (JEV-168) API-015 프로젝트 공식 관계 통합 조회 및 API-016 HR 승인 근거 철회 통합 테스트.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
@Transactional
class ProjectOfficialRelationsApiTests {

    @Autowired
    MockMvc mockMvc;

    @Autowired
    AccessTokenIssuer accessTokenIssuer;

    @Autowired
    UserRepository userRepository;

    @Autowired
    JdbcTemplate jdbcTemplate;

    @Autowired
    StandardEntityRepository standardEntityRepository;

    @MockitoSpyBean
    AiStandardsRefreshClient aiStandardsRefreshClient;

    @MockitoSpyBean
    ConfirmedCareerHook confirmedCareerHook;

    @Test
    void 미인증은_401이고_비_HR_역할은_조회만_가능하며_철회는_403으로_차단된다() throws Exception {
        String tag = uniqueTag();
        String projectId = seedProject("권한프로젝트-" + tag);

        mockMvc.perform(get("/api/v1/projects/{projectId}/official-relations", projectId))
                .andExpect(status().isUnauthorized());
        mockMvc.perform(delete("/api/v1/projects/{projectId}/official-relations/SKILL/1", projectId))
                .andExpect(status().isUnauthorized());

        for (Role role : List.of(Role.EMPLOYEE, Role.TEAM_LEAD, Role.PM)) {
            User user = createUser(role, "유저-" + role.name());
            String token = bearer(user);
            mockMvc.perform(get("/api/v1/projects/{projectId}/official-relations", projectId)
                            .header(HttpHeaders.AUTHORIZATION, token))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.projectId").value(projectId));

            mockMvc.perform(delete("/api/v1/projects/{projectId}/official-relations/SKILL/1", projectId)
                            .header(HttpHeaders.AUTHORIZATION, token))
                    .andExpect(status().isForbidden());
        }
    }

    @Test
    void API_015_공식_관계_조회는_SEED와_HR_CONFIRMED를_중복_제거해_sources로_병합하고_비활성은_제외한다() throws Exception {
        String tag = uniqueTag();
        User hr = createUser(Role.HR, "HR-" + tag);
        String hrToken = bearer(hr);

        String empId = "E_OR_" + tag;
        seedEmployee(empId, "관계직원-" + tag);
        String fileId = seedProfileFile(empId, hr.id());
        String rowId = seedSourceRow(fileId, empId, 10);

        String projectId = seedProject("통합프로젝트-" + tag);
        String clientId = seedClient("한국철도공사-" + tag);
        String domainId = seedDomain("공공철도-" + tag);
        String skillId = seedSkill("JavaOfficial-" + tag);

        // 1) Client: 동일 clientId + FINAL_CUSTOMER에 SEED 1건 + HR_CONFIRMED 1건 -> 1개 항목, sources=[SEED, HR_CONFIRMED]
        seedProjectClientSeed(projectId, clientId, "FINAL_CUSTOMER", true);
        String clientDecId = seedApprovedDecision(rowId, "client", 0, "코레일", "CLIENT", clientId, projectId, "FINAL_CUSTOMER", hr.id());
        seedProjectClientHr(projectId, clientId, "FINAL_CUSTOMER", clientDecId, fileId, true);

        // 비활성 SEED 고객사는 제외되어야 함
        String inactiveClientId = seedClient("비활성고객-" + tag);
        seedProjectClientSeed(projectId, inactiveClientId, "FINAL_CUSTOMER", false);

        // 2) Domain: SEED + HR_CONFIRMED 중복 제거
        seedProjectDomainSeed(projectId, domainId, true);
        String domainDecId = seedApprovedDecision(rowId, "domain", 0, "공공", "DOMAIN", domainId, projectId, null, hr.id());
        seedProjectDomainHr(projectId, domainId, domainDecId, fileId, true);

        // 3) Skill: SEED + HR_CONFIRMED 중복 제거
        seedProjectSkillSeed(projectId, skillId, true);
        String skillDecId = seedApprovedDecision(rowId, "skill", 0, "Java", "SKILL", skillId, projectId, null, hr.id());
        seedProjectSkillHr(projectId, skillId, skillDecId, fileId, true);

        mockMvc.perform(get("/api/v1/projects/{projectId}/official-relations", projectId)
                        .header(HttpHeaders.AUTHORIZATION, hrToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.projectId").value(projectId))
                .andExpect(jsonPath("$.projectName").value("통합프로젝트-" + tag))
                .andExpect(jsonPath("$.clients.length()").value(1))
                .andExpect(jsonPath("$.clients[0].clientId").value(clientId))
                .andExpect(jsonPath("$.clients[0].relationshipKind").value("FINAL_CUSTOMER"))
                .andExpect(jsonPath("$.clients[0].sources[0]").value("SEED"))
                .andExpect(jsonPath("$.clients[0].sources[1]").value("HR_CONFIRMED"))
                .andExpect(jsonPath("$.clients[0].evidenceRows.length()").value(2))
                .andExpect(jsonPath("$.domains.length()").value(1))
                .andExpect(jsonPath("$.domains[0].domainId").value(domainId))
                .andExpect(jsonPath("$.domains[0].sources[0]").value("SEED"))
                .andExpect(jsonPath("$.domains[0].sources[1]").value("HR_CONFIRMED"))
                .andExpect(jsonPath("$.skills.length()").value(1))
                .andExpect(jsonPath("$.skills[0].skillId").value(skillId))
                .andExpect(jsonPath("$.skills[0].sources[0]").value("SEED"))
                .andExpect(jsonPath("$.skills[0].sources[1]").value("HR_CONFIRMED"));

        // 미존재 프로젝트 -> 404
        mockMvc.perform(get("/api/v1/projects/{projectId}/official-relations", "P999999")
                        .header(HttpHeaders.AUTHORIZATION, hrToken))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("PROJECT_NOT_FOUND"));
    }

    @Test
    void API_016_HR_승인_근거는_철회되고_SEED_근거와_오류_요청은_정확히_차단된다() throws Exception {
        String tag = uniqueTag();
        User hr = createUser(Role.HR, "HR-" + tag);
        String hrToken = bearer(hr);

        String empId = "E_RV_" + tag;
        seedEmployee(empId, "철회직원-" + tag);
        String fileId = seedProfileFile(empId, hr.id());
        String jobId = seedProcessingJob(fileId, "SYNCED", 1);
        String rowId = seedSourceRow(fileId, empId, 15);

        String projectId = seedProject("철회대상프로젝트-" + tag);
        String otherProjectId = seedProject("다른프로젝트-" + tag);
        String clientId = seedClient("철회고객-" + tag);
        String domainId = seedDomain("철회도메인-" + tag);
        String skillId = seedSkill("철회기술-" + tag);

        String partDecId = seedApprovedDecision(rowId, "project", 0, "철회대상프로젝트", "PROJECT", projectId, null, null, hr.id());
        seedParticipation(empId, projectId, rowId, partDecId, fileId);

        long seedClientRelId = seedProjectClientSeed(projectId, clientId, "FINAL_CUSTOMER", true);
        String clientDecId = seedApprovedDecision(rowId, "client", 0, "철회고객", "CLIENT", clientId, projectId, "FINAL_CUSTOMER", hr.id());
        long hrClientRelId = seedProjectClientHr(projectId, clientId, "FINAL_CUSTOMER", clientDecId, fileId, true);

        String domainDecId = seedApprovedDecision(rowId, "domain", 0, "철회도메인", "DOMAIN", domainId, projectId, null, hr.id());
        long hrDomainRelId = seedProjectDomainHr(projectId, domainId, domainDecId, fileId, true);

        String skillDecId = seedApprovedDecision(rowId, "skill", 0, "철회기술", "SKILL", skillId, projectId, null, hr.id());
        long hrSkillRelId = seedProjectSkillHr(projectId, skillId, skillDecId, fileId, true);

        // 1) 잘못된 relationType / relationId -> 400
        mockMvc.perform(delete("/api/v1/projects/{projectId}/official-relations/UNKNOWN/{id}", projectId, hrSkillRelId)
                        .header(HttpHeaders.AUTHORIZATION, hrToken))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("CLIENT_VALIDATION_ERROR"));

        mockMvc.perform(delete("/api/v1/projects/{projectId}/official-relations/SKILL/not-a-number", projectId)
                        .header(HttpHeaders.AUTHORIZATION, hrToken))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("CLIENT_VALIDATION_ERROR"));

        // 2) projectId 불일치 또는 미존재 -> 404
        mockMvc.perform(delete("/api/v1/projects/{projectId}/official-relations/SKILL/{id}", otherProjectId, hrSkillRelId)
                        .header(HttpHeaders.AUTHORIZATION, hrToken))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("OFFICIAL_RELATION_NOT_FOUND"));

        mockMvc.perform(delete("/api/v1/projects/{projectId}/official-relations/SKILL/999999999", projectId)
                        .header(HttpHeaders.AUTHORIZATION, hrToken))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("OFFICIAL_RELATION_NOT_FOUND"));

        // 3) SEED 근거 철회 시도 -> 403 SEED_RELATION_IMMUTABLE
        mockMvc.perform(delete("/api/v1/projects/{projectId}/official-relations/CLIENT/{id}", projectId, seedClientRelId)
                        .header(HttpHeaders.AUTHORIZATION, hrToken))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("SEED_RELATION_IMMUTABLE"));

        // 4) HR_CONFIRMED 근거 철회 (CLIENT, DOMAIN -> 그래프 재동기화 예약 + 훅 호출, SKILL -> 미호출)
        // 여기서는 철회가 작업을 PENDING으로 예약하는지만 본다. 테스트 설정은 그래프 동기화가 꺼져 있어
        // 실제 훅이 돌면 FAILED로 바꾸므로 막아 둔다. 실제 반영은 ProjectOfficialRelationsGraphSyncTests가 확인한다.
        reset(confirmedCareerHook);
        doNothing().when(confirmedCareerHook).onCareerConfirmed(any());
        String beforeVersion = standardEntityRepository.currentCatalogVersion();

        mockMvc.perform(delete("/api/v1/projects/{projectId}/official-relations/CLIENT/{id}", projectId, hrClientRelId)
                        .header(HttpHeaders.AUTHORIZATION, hrToken))
                .andExpect(status().isNoContent());
        mockMvc.perform(delete("/api/v1/projects/{projectId}/official-relations/DOMAIN/{id}", projectId, hrDomainRelId)
                        .header(HttpHeaders.AUTHORIZATION, hrToken))
                .andExpect(status().isNoContent());

        verify(confirmedCareerHook, times(2)).onCareerConfirmed(any());
        assertThat(jdbcTemplate.queryForObject(
                "SELECT graph_sync_status FROM processing_job WHERE id = ?", String.class, jobId))
                .isEqualTo("PENDING");
        assertThat(jdbcTemplate.queryForObject(
                "SELECT graph_target_revision FROM processing_job WHERE id = ?", Integer.class, jobId))
                .isEqualTo(3);

        reset(confirmedCareerHook);
        mockMvc.perform(delete("/api/v1/projects/{projectId}/official-relations/SKILL/{id}", projectId, hrSkillRelId)
                        .header(HttpHeaders.AUTHORIZATION, hrToken))
                .andExpect(status().isNoContent());
        verify(confirmedCareerHook, never()).onCareerConfirmed(any());

        String afterVersion = standardEntityRepository.currentCatalogVersion();
        assertThat(afterVersion).isNotEqualTo(beforeVersion);
        verify(aiStandardsRefreshClient, atLeastOnce()).notifyRefresh(afterVersion);

        // 철회 후 재조회: CLIENT는 SEED만 남고 DOMAIN·SKILL은 비어 있음
        mockMvc.perform(get("/api/v1/projects/{projectId}/official-relations", projectId)
                        .header(HttpHeaders.AUTHORIZATION, hrToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.clients.length()").value(1))
                .andExpect(jsonPath("$.clients[0].sources.length()").value(1))
                .andExpect(jsonPath("$.clients[0].sources[0]").value("SEED"))
                .andExpect(jsonPath("$.domains.length()").value(0))
                .andExpect(jsonPath("$.skills.length()").value(0));

        // 이미 철회된 근거 재철회 시 404
        mockMvc.perform(delete("/api/v1/projects/{projectId}/official-relations/SKILL/{id}", projectId, hrSkillRelId)
                        .header(HttpHeaders.AUTHORIZATION, hrToken))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("OFFICIAL_RELATION_NOT_FOUND"));
    }

    private User createUser(Role role, String name) {
        return userRepository.insert(
                "or-" + UUID.randomUUID() + "@sk.com",
                "$2a$10$dummyhashdummyhashdummyhashdummyhashdummyhashdummyha",
                name,
                role,
                null
        );
    }

    private String bearer(User user) {
        return "Bearer " + accessTokenIssuer.issue(user);
    }

    private void seedEmployee(String id, String name) {
        jdbcTemplate.update("INSERT INTO employee (id, display_name) VALUES (?, ?)", id, name);
    }

    private String seedProfileFile(String empId, long uploadedBy) {
        String fileId = "pf-" + UUID.randomUUID().toString().substring(0, 12);
        String sha = (UUID.randomUUID().toString() + UUID.randomUUID()).replace("-", "");
        jdbcTemplate.update("""
                INSERT INTO profile_file (
                    id, employee_id, input_kind, file_name, storage_path,
                    sha256, version, status, is_active, uploaded_by, uploaded_at
                )
                VALUES (?, ?, 'MARKDOWN', 'profile.md', ?, ?, 1, 'COMPLETED', TRUE, ?, NOW())
                """,
                fileId, empId, "profiles/" + empId + "/" + fileId + ".md", sha, uploadedBy
        );
        return fileId;
    }

    private String seedSourceRow(String fileId, String empId, int line) {
        String rowId = fileId + ":" + line;
        jdbcTemplate.update(
                "INSERT INTO source_row (id, file_id, employee_id, line, section, cells) VALUES (?, ?, ?, ?, 'project', '{}'::jsonb)",
                rowId, fileId, empId, line
        );
        return rowId;
    }

    private String seedProcessingJob(String fileId, String graphSyncStatus, int graphTargetRevision) {
        String jobId = "job-" + UUID.randomUUID().toString().substring(0, 12);
        jdbcTemplate.update("""
                INSERT INTO processing_job (
                    id, file_id, attempt, status, graph_sync_status, graph_target_revision, deadline_at
                )
                VALUES (?, ?, 1, 'SUCCEEDED', ?, ?, NOW() + INTERVAL '10 minutes')
                """, jobId, fileId, graphSyncStatus, graphTargetRevision);
        return jobId;
    }

    private void seedParticipation(
            String empId,
            String projectId,
            String sourceRowId,
            String decisionId,
            String sourceFileId
    ) {
        jdbcTemplate.update("""
                INSERT INTO participation (
                    id, employee_id, project_id, start_date, end_date, is_ongoing,
                    relation_type, source_row_id, decision_id, source_file_id, is_active
                )
                VALUES (?, ?, ?, DATE '2025-01-01', DATE '2025-12-31', FALSE, 'DIRECT', ?, ?, ?, TRUE)
                """,
                "part-" + UUID.randomUUID().toString().substring(0, 12),
                empId, projectId, sourceRowId, decisionId, sourceFileId
        );
    }

    private String seedProject(String name) {
        String id = "P9" + String.format("%05d", Math.abs(UUID.randomUUID().hashCode()) % 100000);
        jdbcTemplate.update("""
                INSERT INTO project (id, name, business_type, project_year, contract_start_month)
                VALUES (?, ?, '구축', 2025, '2025-01')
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

    private String seedSkill(String name) {
        String id = "S9" + String.format("%04d", Math.abs(UUID.randomUUID().hashCode()) % 10000);
        jdbcTemplate.update("INSERT INTO skill (id, name, kind) VALUES (?, ?, '언어')", id, name);
        return id;
    }

    private String seedApprovedDecision(
            String sourceRowId,
            String sourceField,
            int fragmentIndex,
            String rawText,
            String entityType,
            String standardId,
            String approvedProjectId,
            String approvedClientKind,
            long actorUserId
    ) {
        String id = "dec-" + UUID.randomUUID().toString().substring(0, 12);
        jdbcTemplate.update("""
                INSERT INTO decision_log (
                    id, source_row_id, mention_id, source_field, fragment_index,
                    raw_text, entity_type, standard_id, status, method,
                    actor_user_id, approved_project_id, approved_client_kind, is_latest
                )
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, 'HR_CONFIRMED', 'HR', ?, ?, ?, TRUE)
                """,
                id, sourceRowId, sourceRowId + ":" + sourceField + ":" + fragmentIndex,
                sourceField, fragmentIndex, rawText, entityType, standardId,
                actorUserId, approvedProjectId, approvedClientKind
        );
        return id;
    }

    private long seedProjectClientSeed(String projectId, String clientId, String kind, boolean isActive) {
        Long id = jdbcTemplate.queryForObject("""
                INSERT INTO project_client (project_id, client_id, relationship_kind, source, is_active)
                VALUES (?, ?, ?, 'SEED', ?)
                RETURNING id
                """, Long.class, projectId, clientId, kind, isActive);
        return id == null ? 0L : id;
    }

    private long seedProjectClientHr(
            String projectId,
            String clientId,
            String kind,
            String decisionId,
            String sourceFileId,
            boolean isActive
    ) {
        Long id = jdbcTemplate.queryForObject("""
                INSERT INTO project_client (
                    project_id, client_id, relationship_kind, source, decision_id, source_file_id, is_active
                )
                VALUES (?, ?, ?, 'HR_CONFIRMED', ?, ?, ?)
                RETURNING id
                """, Long.class, projectId, clientId, kind, decisionId, sourceFileId, isActive);
        return id == null ? 0L : id;
    }

    private long seedProjectDomainSeed(String projectId, String domainId, boolean isActive) {
        Long id = jdbcTemplate.queryForObject("""
                INSERT INTO project_domain (project_id, domain_id, source, is_active)
                VALUES (?, ?, 'SEED', ?)
                RETURNING id
                """, Long.class, projectId, domainId, isActive);
        return id == null ? 0L : id;
    }

    private long seedProjectDomainHr(
            String projectId,
            String domainId,
            String decisionId,
            String sourceFileId,
            boolean isActive
    ) {
        Long id = jdbcTemplate.queryForObject("""
                INSERT INTO project_domain (project_id, domain_id, source, decision_id, source_file_id, is_active)
                VALUES (?, ?, 'HR_CONFIRMED', ?, ?, ?)
                RETURNING id
                """, Long.class, projectId, domainId, decisionId, sourceFileId, isActive);
        return id == null ? 0L : id;
    }

    private long seedProjectSkillSeed(String projectId, String skillId, boolean isActive) {
        Long id = jdbcTemplate.queryForObject("""
                INSERT INTO project_skill (project_id, skill_id, source, is_active)
                VALUES (?, ?, 'SEED', ?)
                RETURNING id
                """, Long.class, projectId, skillId, isActive);
        return id == null ? 0L : id;
    }

    private long seedProjectSkillHr(
            String projectId,
            String skillId,
            String decisionId,
            String sourceFileId,
            boolean isActive
    ) {
        Long id = jdbcTemplate.queryForObject("""
                INSERT INTO project_skill (project_id, skill_id, source, decision_id, source_file_id, is_active)
                VALUES (?, ?, 'HR_CONFIRMED', ?, ?, ?)
                RETURNING id
                """, Long.class, projectId, skillId, decisionId, sourceFileId, isActive);
        return id == null ? 0L : id;
    }

    private static String uniqueTag() {
        return UUID.randomUUID().toString().replace("-", "").substring(0, 8);
    }
}
