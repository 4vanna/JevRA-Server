package com.jevra.server.standard;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.reset;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jevra.server.TestcontainersConfiguration;
import com.jevra.server.auth.AccessTokenIssuer;
import com.jevra.server.graph.GraphSyncService;
import com.jevra.server.review.ConfirmedCareerGraphBuilder;
import com.jevra.server.user.Role;
import com.jevra.server.user.User;
import com.jevra.server.user.UserRepository;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.data.neo4j.core.Neo4jClient;
import org.springframework.http.HttpHeaders;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.MockMvc;
import org.testcontainers.neo4j.Neo4jContainer;
import org.testcontainers.utility.DockerImageName;

/**
 * #108 (JEV-168) API-016 프로젝트 공식 관계 철회 시 Neo4j CareerGraph 재동기화 통합 검증.
 */
@SpringBootTest(properties = "jevra.review.graph-sync.enabled=true")
@AutoConfigureMockMvc
@Import({TestcontainersConfiguration.class, ProjectOfficialRelationsGraphSyncTests.Neo4jConfig.class})
class ProjectOfficialRelationsGraphSyncTests {

    @TestConfiguration(proxyBeanMethods = false)
    static class Neo4jConfig {
        @Bean
        @ServiceConnection
        Neo4jContainer neo4jContainer() {
            return new Neo4jContainer(DockerImageName.parse("neo4j:5.26.32"));
        }
    }

    @Autowired
    MockMvc mockMvc;

    @Autowired
    AccessTokenIssuer accessTokenIssuer;

    @Autowired
    UserRepository userRepository;

    @Autowired
    JdbcTemplate jdbcTemplate;

    @Autowired
    ConfirmedCareerGraphBuilder graphBuilder;

    @MockitoSpyBean
    GraphSyncService graphSyncService;

    @Autowired
    Neo4jClient neo4j;

    private final List<String> seededEmployeeIds = new ArrayList<>();
    private final List<String> seededProjectIds = new ArrayList<>();
    private final List<String> seededClientIds = new ArrayList<>();
    private final List<String> seededDomainIds = new ArrayList<>();
    private final List<Long> seededUserIds = new ArrayList<>();

    @BeforeEach
    void cleanNeo4j() {
        reset(graphSyncService);
        neo4j.query("MATCH (n) DETACH DELETE n").run();
    }

    @AfterEach
    void cleanupSeededPostgresRows() {
        for (String projectId : seededProjectIds) {
            jdbcTemplate.update("DELETE FROM project_client WHERE project_id = ?", projectId);
            jdbcTemplate.update("DELETE FROM project_domain WHERE project_id = ?", projectId);
            jdbcTemplate.update("DELETE FROM participation WHERE project_id = ?", projectId);
        }
        for (String empId : seededEmployeeIds) {
            jdbcTemplate.update(
                    "DELETE FROM decision_log WHERE source_row_id IN (SELECT id FROM source_row WHERE employee_id = ?)",
                    empId
            );
            jdbcTemplate.update(
                    "DELETE FROM processing_job WHERE file_id IN (SELECT id FROM profile_file WHERE employee_id = ?)",
                    empId
            );
            jdbcTemplate.update("DELETE FROM source_row WHERE employee_id = ?", empId);
            jdbcTemplate.update("DELETE FROM profile_file WHERE employee_id = ?", empId);
            jdbcTemplate.update("DELETE FROM employee WHERE id = ?", empId);
        }
        for (String projectId : seededProjectIds) {
            jdbcTemplate.update("DELETE FROM project WHERE id = ?", projectId);
        }
        for (String clientId : seededClientIds) {
            jdbcTemplate.update("DELETE FROM client WHERE id = ?", clientId);
        }
        for (String domainId : seededDomainIds) {
            jdbcTemplate.update("DELETE FROM domain WHERE id = ?", domainId);
        }
        for (Long userId : seededUserIds) {
            jdbcTemplate.update("DELETE FROM users WHERE id = ?", userId);
        }
        seededEmployeeIds.clear();
        seededProjectIds.clear();
        seededClientIds.clear();
        seededDomainIds.clear();
        seededUserIds.clear();
    }

    @Test
    void HR_승인_고객사와_도메인_철회시_Neo4j_그래프에서도_제거되고_SYNCED_상태를_기록한다() throws Exception {
        String tag = uniqueTag();
        User hr = createHrUser("HR-GS-" + tag);
        String hrToken = "Bearer " + accessTokenIssuer.issue(hr);

        String empId = "E_GS_" + tag;
        String projectId = "P9" + String.format("%05d", Math.abs(UUID.randomUUID().hashCode()) % 100000);
        String clientId = "C9" + String.format("%04d", Math.abs(UUID.randomUUID().hashCode()) % 10000);
        String domainId = "D9" + String.format("%04d", Math.abs(UUID.randomUUID().hashCode()) % 10000);

        seedGraphFixture(empId, projectId, clientId, domainId, hr.id());
        String fileId = findActiveFileId(empId);
        String jobId = seedProcessingJob(fileId, "SYNCED", 1);
        String rowId = fileId + ":10";

        String clientDecId = seedApprovedDecision(rowId, "client", 0, "철회고객", "CLIENT", clientId, projectId, "FINAL_CUSTOMER", hr.id());
        long hrClientRelId = seedProjectClientHr(projectId, clientId, clientDecId, fileId);
        String domainDecId = seedApprovedDecision(rowId, "domain", 0, "철회도메인", "DOMAIN", domainId, projectId, null, hr.id());
        long hrDomainRelId = seedProjectDomainHr(projectId, domainId, domainDecId, fileId);

        // 1) 초기 확정 경력을 Neo4j에 적재 — FOR_CLIENT(C1)와 Project.domainIds([D1]) 존재 확인
        graphSyncService.sync(graphBuilder.buildForEmployee(empId).orElseThrow(), LocalDate.of(2026, 12, 3));
        assertThat(countForClient(projectId, clientId)).isEqualTo(1L);
        assertThat(projectDomainIds(projectId)).containsExactly(domainId);

        // 2) HR_CONFIRMED 고객사 관계 철회 -> Neo4j FOR_CLIENT 제거 + SYNCED(rev=2)
        mockMvc.perform(delete("/api/v1/projects/{projectId}/official-relations/CLIENT/{id}", projectId, hrClientRelId)
                        .header(HttpHeaders.AUTHORIZATION, hrToken))
                .andExpect(status().isNoContent());

        assertThat(countForClient(projectId, clientId)).isZero();
        assertThat(projectDomainIds(projectId)).containsExactly(domainId);
        assertThat(jdbcTemplate.queryForObject(
                "SELECT graph_sync_status FROM processing_job WHERE id = ?", String.class, jobId))
                .isEqualTo("SYNCED");
        assertThat(jdbcTemplate.queryForObject(
                "SELECT graph_applied_revision FROM processing_job WHERE id = ?", Integer.class, jobId))
                .isEqualTo(2);

        // 3) HR_CONFIRMED 도메인 관계 철회 -> Neo4j Project.domainIds에서 제거 + SYNCED(rev=3)
        mockMvc.perform(delete("/api/v1/projects/{projectId}/official-relations/DOMAIN/{id}", projectId, hrDomainRelId)
                        .header(HttpHeaders.AUTHORIZATION, hrToken))
                .andExpect(status().isNoContent());

        assertThat(projectDomainIds(projectId)).isEmpty();
        assertThat(jdbcTemplate.queryForObject(
                "SELECT graph_sync_status FROM processing_job WHERE id = ?", String.class, jobId))
                .isEqualTo("SYNCED");
        assertThat(jdbcTemplate.queryForObject(
                "SELECT graph_applied_revision FROM processing_job WHERE id = ?", Integer.class, jobId))
                .isEqualTo(3);
    }

    @Test
    void 그래프_동기화가_실패해도_PG_철회는_유지되고_재시도_가능하도록_FAILED_상태를_남긴다() throws Exception {
        String tag = uniqueTag();
        User hr = createHrUser("HR-GSF-" + tag);
        String hrToken = "Bearer " + accessTokenIssuer.issue(hr);

        String empId = "E_GSF_" + tag;
        String projectId = "P9" + String.format("%05d", Math.abs(UUID.randomUUID().hashCode()) % 100000);
        String clientId = "C9" + String.format("%04d", Math.abs(UUID.randomUUID().hashCode()) % 10000);
        String domainId = "D9" + String.format("%04d", Math.abs(UUID.randomUUID().hashCode()) % 10000);

        seedGraphFixture(empId, projectId, clientId, domainId, hr.id());
        String fileId = findActiveFileId(empId);
        String jobId = seedProcessingJob(fileId, "SYNCED", 1);
        String rowId = fileId + ":10";

        String clientDecId = seedApprovedDecision(rowId, "client", 0, "실패고객", "CLIENT", clientId, projectId, "FINAL_CUSTOMER", hr.id());
        long hrClientRelId = seedProjectClientHr(projectId, clientId, clientDecId, fileId);

        doThrow(new RuntimeException("Neo4j transient error")).when(graphSyncService).sync(any(), any());

        mockMvc.perform(delete("/api/v1/projects/{projectId}/official-relations/CLIENT/{id}", projectId, hrClientRelId)
                        .header(HttpHeaders.AUTHORIZATION, hrToken))
                .andExpect(status().isNoContent());

        assertThat(jdbcTemplate.queryForObject(
                "SELECT is_active FROM project_client WHERE id = ?", Boolean.class, hrClientRelId))
                .isFalse();
        assertThat(jdbcTemplate.queryForObject(
                "SELECT graph_sync_status FROM processing_job WHERE id = ?", String.class, jobId))
                .isEqualTo("FAILED");
    }

    private long countForClient(String projectId, String clientId) {
        return neo4j.query("""
                        MATCH (:Project {projectId: $projectId})-[r:FOR_CLIENT]->(:Client {clientId: $clientId})
                        RETURN count(r) AS c
                        """)
                .bind(projectId).to("projectId")
                .bind(clientId).to("clientId")
                .fetchAs(Long.class)
                .one()
                .orElse(0L);
    }

    @SuppressWarnings("unchecked")
    private List<String> projectDomainIds(String projectId) {
        return neo4j.query("MATCH (p:Project {projectId: $projectId}) RETURN coalesce(p.domainIds, []) AS domainIds")
                .bind(projectId).to("projectId")
                .fetch()
                .one()
                .map(row -> (List<String>) row.get("domainIds"))
                .orElse(List.of());
    }

    private User createHrUser(String name) {
        User user = userRepository.insert(
                "or-gs-" + UUID.randomUUID() + "@sk.com",
                "$2a$10$dummyhashdummyhashdummyhashdummyhashdummyhashdummyha",
                name,
                Role.HR,
                null
        );
        seededUserIds.add(user.id());
        return user;
    }

    private void seedGraphFixture(String empId, String projectId, String clientId, String domainId, long uploadedBy) {
        seededEmployeeIds.add(empId);
        seededProjectIds.add(projectId);
        seededClientIds.add(clientId);
        seededDomainIds.add(domainId);
        jdbcTemplate.update("INSERT INTO employee (id, display_name) VALUES (?, ?)", empId, "그래프직원-" + empId);
        jdbcTemplate.update("""
                INSERT INTO project (id, name, business_type, project_year, contract_start_month)
                VALUES (?, ?, '구축', 2025, '2025-01')
                """, projectId, "그래프프로젝트-" + projectId);
        jdbcTemplate.update("INSERT INTO client (id, name) VALUES (?, ?)", clientId, "그래프고객-" + clientId);
        jdbcTemplate.update("INSERT INTO domain (id, name) VALUES (?, ?)", domainId, "그래프도메인-" + domainId);

        String fileId = "pf-" + UUID.randomUUID().toString().substring(0, 12);
        String sha = (UUID.randomUUID().toString() + UUID.randomUUID()).replace("-", "");
        jdbcTemplate.update("""
                INSERT INTO profile_file (
                    id, employee_id, input_kind, file_name, storage_path,
                    sha256, version, status, is_active, uploaded_by, uploaded_at
                )
                VALUES (?, ?, 'MARKDOWN', 'profile.md', ?, ?, 1, 'COMPLETED', TRUE, ?, NOW())
                """, fileId, empId, "profiles/" + empId + "/" + fileId + ".md", sha, uploadedBy);

        String rowId = fileId + ":10";
        jdbcTemplate.update(
                "INSERT INTO source_row (id, file_id, employee_id, line, section, cells) VALUES (?, ?, ?, 10, 'project', '{}'::jsonb)",
                rowId, fileId, empId
        );
        String partDecId = seedApprovedDecision(rowId, "project", 0, "그래프프로젝트", "PROJECT", projectId, null, null, uploadedBy);
        jdbcTemplate.update("""
                INSERT INTO participation (
                    id, employee_id, project_id, start_date, end_date, is_ongoing,
                    relation_type, source_row_id, decision_id, source_file_id, is_active
                )
                VALUES (?, ?, ?, DATE '2025-01-01', DATE '2025-12-31', FALSE, 'DIRECT', ?, ?, ?, TRUE)
                """, "part-" + UUID.randomUUID().toString().substring(0, 12), empId, projectId, rowId, partDecId, fileId);
    }

    private String findActiveFileId(String empId) {
        return jdbcTemplate.queryForObject(
                "SELECT id FROM profile_file WHERE employee_id = ? AND is_active = TRUE",
                String.class,
                empId
        );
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

    private long seedProjectClientHr(String projectId, String clientId, String decisionId, String sourceFileId) {
        Long id = jdbcTemplate.queryForObject("""
                INSERT INTO project_client (
                    project_id, client_id, relationship_kind, source, decision_id, source_file_id, is_active
                )
                VALUES (?, ?, 'FINAL_CUSTOMER', 'HR_CONFIRMED', ?, ?, TRUE)
                RETURNING id
                """, Long.class, projectId, clientId, decisionId, sourceFileId);
        return id == null ? 0L : id;
    }

    private long seedProjectDomainHr(String projectId, String domainId, String decisionId, String sourceFileId) {
        Long id = jdbcTemplate.queryForObject("""
                INSERT INTO project_domain (project_id, domain_id, source, decision_id, source_file_id, is_active)
                VALUES (?, ?, 'HR_CONFIRMED', ?, ?, TRUE)
                RETURNING id
                """, Long.class, projectId, domainId, decisionId, sourceFileId);
        return id == null ? 0L : id;
    }

    private static String uniqueTag() {
        return UUID.randomUUID().toString().replace("-", "").substring(0, 8);
    }
}
