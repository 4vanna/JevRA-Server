package com.jevra.server.review;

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
import java.sql.Timestamp;
import java.time.Instant;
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

/**
 * #83 (JEV-160) API-065 {@code GET /api/v1/decisions} HR 전체 판정 이력 목록 조회 통합 테스트.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
class HrDecisionListApiTests {

    @Autowired
    MockMvc mockMvc;

    @Autowired
    AccessTokenIssuer accessTokenIssuer;

    @Autowired
    UserRepository userRepository;

    @Autowired
    JdbcTemplate jdbcTemplate;

    @Test
    void 비_HR_역할은_403으로_차단되고_미인증은_401을_반환한다() throws Exception {
        mockMvc.perform(get("/api/v1/decisions"))
                .andExpect(status().isUnauthorized());

        for (Role role : List.of(Role.EMPLOYEE, Role.TEAM_LEAD, Role.PM)) {
            User user = createUser(role, "사용자-" + role.name());
            mockMvc.perform(get("/api/v1/decisions")
                            .header(HttpHeaders.AUTHORIZATION, bearer(user)))
                    .andExpect(status().isForbidden());
        }
    }

    @Test
    void HR이_전체_파일_판정_이력을_다조건_필터와_페이지네이션으로_한번에_조회한다() throws Exception {
        String tag = uniqueTag();
        User hr = createUser(Role.HR, "김인사-" + tag);
        String hrToken = bearer(hr);

        String emp1 = "EMP_DL1_" + tag;
        String emp2 = "EMP_DL2_" + tag;
        seedEmployee(emp1, "구성원일-" + tag);
        seedEmployee(emp2, "구성원이-" + tag);

        String file1 = seedProfileFile(emp1, hr.id());
        String file2 = seedProfileFile(emp2, hr.id());
        String row1 = seedSourceRow(file1, emp1, 10);
        String row2 = seedSourceRow(file2, emp2, 20);

        String roleId = seedRole("표준역할-" + tag);
        String certId = seedCertification("표준자격증-" + tag);

        Instant t1 = Instant.parse("2026-11-10T01:00:00Z");
        Instant t2 = Instant.parse("2026-11-15T05:00:00Z");
        Instant t3 = Instant.parse("2026-11-20T09:00:00Z");
        Instant t4 = Instant.parse("2026-11-25T12:00:00Z");

        // 1) emp1 - 이전 판정(is_latest = false) -> HR 확정으로 교체됨
        String oldDecId = seedDecision(
                row1, "role", 0, "InfraSA-" + tag, "ROLE", null,
                "REVIEW_REQUIRED", "LOW_CONFIDENCE", "JEV", 0.74,
                null, null, null, false, t1
        );
        // 2) emp1 - HR 확정(is_latest = true, standardName·actorUserName·reason 포함)
        String hrConfirmedId = seedDecision(
                row1, "role", 0, "InfraSA-" + tag, "ROLE", roleId,
                "HR_CONFIRMED", "LOW_CONFIDENCE", "HR", 0.74,
                hr.id(), "표준 역할 확정-" + tag, oldDecId, true, t2
        );
        // 3) emp2 - 자동 확정 자격증(is_latest = true)
        String autoCertId = seedDecision(
                row2, "cert", 0, "정보처리기사-" + tag, "CERTIFICATION", certId,
                "AUTO_CONFIRMED", null, "RULE", 0.98,
                null, null, null, true, t3
        );
        // 4) emp2 - HR 제외(is_latest = true)
        String excludedId = seedDecision(
                row2, "skill", 1, "기타메모-" + tag, "SKILL", null,
                "EXCLUDED", "NEW", "HR", 0.40,
                hr.id(), "대상 밖 제외-" + tag, null, true, t4
        );

        // 1) q=tag로 우리 테스트 데이터만 격리 조회 (기본 latestOnly=true -> 최신 3건, createdAt DESC)
        MvcResult latestResult = mockMvc.perform(get("/api/v1/decisions")
                        .param("q", tag)
                        .header(HttpHeaders.AUTHORIZATION, hrToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalElements").value(3))
                .andExpect(jsonPath("$.page").value(0))
                .andExpect(jsonPath("$.size").value(20))
                .andReturn();
        List<String> latestIds = JsonPath.read(latestResult.getResponse().getContentAsString(), "$.items[*].decisionId");
        assertThat(latestIds).containsExactly(excludedId, autoCertId, hrConfirmedId);

        // 2) latestOnly=false -> 이전 이력(oldDecId)까지 포함 4건
        MvcResult allResult = mockMvc.perform(get("/api/v1/decisions")
                        .param("q", tag)
                        .param("latestOnly", "false")
                        .header(HttpHeaders.AUTHORIZATION, hrToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalElements").value(4))
                .andReturn();
        List<String> allIds = JsonPath.read(allResult.getResponse().getContentAsString(), "$.items[*].decisionId");
        assertThat(allIds).containsExactly(excludedId, autoCertId, hrConfirmedId, oldDecId);

        // 3) HR 확정 응답 필드 전체 검증 (표준명 검색 q 포함)
        mockMvc.perform(get("/api/v1/decisions")
                        .param("status", "HR_CONFIRMED")
                        .param("entityType", "ROLE")
                        .param("method", "HR")
                        .param("employeeId", emp1)
                        .param("q", "표준역할-" + tag)
                        .header(HttpHeaders.AUTHORIZATION, hrToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalElements").value(1))
                .andExpect(jsonPath("$.items[0].decisionId").value(hrConfirmedId))
                .andExpect(jsonPath("$.items[0].fileId").value(file1))
                .andExpect(jsonPath("$.items[0].employeeId").value(emp1))
                .andExpect(jsonPath("$.items[0].entityType").value("ROLE"))
                .andExpect(jsonPath("$.items[0].rawText").value("InfraSA-" + tag))
                .andExpect(jsonPath("$.items[0].status").value("HR_CONFIRMED"))
                .andExpect(jsonPath("$.items[0].method").value("HR"))
                .andExpect(jsonPath("$.items[0].hrReason").value("LOW_CONFIDENCE"))
                .andExpect(jsonPath("$.items[0].standardId").value(roleId))
                .andExpect(jsonPath("$.items[0].standardName").value("표준역할-" + tag))
                .andExpect(jsonPath("$.items[0].confidence").value(0.74))
                .andExpect(jsonPath("$.items[0].actorUserName").value("김인사-" + tag))
                .andExpect(jsonPath("$.items[0].reason").value("표준 역할 확정-" + tag))
                .andExpect(jsonPath("$.items[0].createdAt").value(t2.toString()));

        // 4) entityType 별칭(CERT_NAME -> CERTIFICATION) 필터
        mockMvc.perform(get("/api/v1/decisions")
                        .param("entityType", "CERT_NAME")
                        .param("employeeId", emp2)
                        .header(HttpHeaders.AUTHORIZATION, hrToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalElements").value(1))
                .andExpect(jsonPath("$.items[0].decisionId").value(autoCertId))
                .andExpect(jsonPath("$.items[0].standardName").value("표준자격증-" + tag));

        // 5) 기간 필터 (from/to: ISO-8601 및 YYYY-MM-DD 모두 지원)
        mockMvc.perform(get("/api/v1/decisions")
                        .param("q", tag)
                        .param("from", "2026-11-15T00:00:00Z")
                        .param("to", "2026-11-21T00:00:00Z")
                        .header(HttpHeaders.AUTHORIZATION, hrToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalElements").value(2))
                .andExpect(jsonPath("$.items[0].decisionId").value(autoCertId))
                .andExpect(jsonPath("$.items[1].decisionId").value(hrConfirmedId));

        mockMvc.perform(get("/api/v1/decisions")
                        .param("q", tag)
                        .param("from", "2026-11-20")
                        .param("to", "2026-11-20")
                        .header(HttpHeaders.AUTHORIZATION, hrToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalElements").value(1))
                .andExpect(jsonPath("$.items[0].decisionId").value(autoCertId));

        // 6) 페이지네이션 (page=0&size=2 -> 2건, page=1&size=2 -> 1건, totalElements=3)
        mockMvc.perform(get("/api/v1/decisions")
                        .param("q", tag)
                        .param("page", "0")
                        .param("size", "2")
                        .header(HttpHeaders.AUTHORIZATION, hrToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalElements").value(3))
                .andExpect(jsonPath("$.items.length()").value(2))
                .andExpect(jsonPath("$.items[0].decisionId").value(excludedId))
                .andExpect(jsonPath("$.items[1].decisionId").value(autoCertId));

        mockMvc.perform(get("/api/v1/decisions")
                        .param("q", tag)
                        .param("page", "1")
                        .param("size", "2")
                        .header(HttpHeaders.AUTHORIZATION, hrToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalElements").value(3))
                .andExpect(jsonPath("$.items.length()").value(1))
                .andExpect(jsonPath("$.items[0].decisionId").value(hrConfirmedId));

        // 7) 잘못된 파라미터 검증 (400 CLIENT_VALIDATION_ERROR)
        mockMvc.perform(get("/api/v1/decisions")
                        .param("from", "2026-12-02T00:00:00Z")
                        .param("to", "2026-12-01T00:00:00Z")
                        .header(HttpHeaders.AUTHORIZATION, hrToken))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("CLIENT_VALIDATION_ERROR"));

        mockMvc.perform(get("/api/v1/decisions")
                        .param("from", "not-a-date")
                        .header(HttpHeaders.AUTHORIZATION, hrToken))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("CLIENT_VALIDATION_ERROR"));

        mockMvc.perform(get("/api/v1/decisions")
                        .param("entityType", "UNKNOWN_TYPE")
                        .header(HttpHeaders.AUTHORIZATION, hrToken))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("CLIENT_VALIDATION_ERROR"));
    }

    private User createUser(Role role, String name) {
        return userRepository.insert(
                "dl-" + UUID.randomUUID() + "@sk.com",
                "$2a$10$dummyhashdummyhashdummyhashdummyhashdummyhashdummyha",
                name,
                role,
                null
        );
    }

    private String bearer(User user) {
        return "Bearer " + accessTokenIssuer.issue(user);
    }

    private void seedEmployee(String employeeId, String displayName) {
        jdbcTemplate.update(
                "INSERT INTO employee (id, display_name) VALUES (?, ?) ON CONFLICT (id) DO NOTHING",
                employeeId, displayName
        );
    }

    private String seedProfileFile(String employeeId, long uploadedBy) {
        String fileId = "file-" + UUID.randomUUID().toString().replace("-", "");
        String sha = (UUID.randomUUID().toString() + UUID.randomUUID()).replace("-", "");
        jdbcTemplate.update("""
                INSERT INTO profile_file (
                    id, employee_id, input_kind, file_name, storage_path,
                    sha256, version, status, is_active, uploaded_by
                )
                VALUES (?, ?, 'MARKDOWN', 'profile.md', ?, ?, 1, 'REVIEW_REQUIRED', FALSE, ?)
                """, fileId, employeeId, "profiles/" + employeeId + "/" + fileId + ".md", sha, uploadedBy);
        return fileId;
    }

    private String seedSourceRow(String fileId, String employeeId, int line) {
        String rowId = fileId + ":" + line;
        jdbcTemplate.update("""
                INSERT INTO source_row (id, file_id, employee_id, line, section, cells)
                VALUES (?, ?, ?, ?, 'project', '{}'::jsonb)
                """, rowId, fileId, employeeId, line);
        return rowId;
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

    private String seedDecision(
            String sourceRowId,
            String sourceField,
            int fragmentIndex,
            String rawText,
            String entityType,
            String standardId,
            String status,
            String hrReason,
            String method,
            double confidence,
            Long actorUserId,
            String reason,
            String previousDecisionId,
            boolean isLatest,
            Instant createdAt
    ) {
        String id = "dec-" + UUID.randomUUID().toString().replace("-", "");
        jdbcTemplate.update("""
                INSERT INTO decision_log (
                    id, source_row_id, mention_id, source_field, fragment_index,
                    raw_text, entity_type, standard_id, status, hr_reason,
                    method, confidence, actor_user_id, reason,
                    previous_decision_id, is_latest, created_at
                )
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """,
                id,
                sourceRowId,
                sourceRowId + ":" + sourceField + ":" + fragmentIndex,
                sourceField,
                fragmentIndex,
                rawText,
                entityType,
                standardId,
                status,
                hrReason,
                method,
                confidence,
                actorUserId,
                reason,
                previousDecisionId,
                isLatest,
                Timestamp.from(createdAt)
        );
        return id;
    }

    private static String uniqueTag() {
        return UUID.randomUUID().toString().replace("-", "").substring(0, 8);
    }
}
