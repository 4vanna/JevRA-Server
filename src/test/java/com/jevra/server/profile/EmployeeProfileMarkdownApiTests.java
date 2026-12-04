package com.jevra.server.profile;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jevra.server.TestcontainersConfiguration;
import com.jevra.server.auth.AccessTokenIssuer;
import com.jevra.server.profile.storage.ProfileFileStorage;
import com.jevra.server.user.Role;
import com.jevra.server.user.User;
import com.jevra.server.user.UserRepository;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

/**
 * #119 (JEV-173) {@code GET /api/v1/employees/{employeeId}/profile} 통합 검증:
 * 역할별 조회 범위(HR·PM 전사, 팀장 팀원·본인, 직원 본인), 범위 밖 403, 없는 구성원 404, 승인본만 반환.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
class EmployeeProfileMarkdownApiTests {

    @Autowired
    MockMvc mockMvc;

    @Autowired
    AccessTokenIssuer accessTokenIssuer;

    @Autowired
    UserRepository userRepository;

    @Autowired
    ProfileFileStorage storage;

    @Autowired
    JdbcTemplate jdbcTemplate;

    private String lead;
    private String member;
    private String other;
    private String memberMarkdown;
    private String memberFileId;

    @BeforeEach
    void seed() throws Exception {
        String tag = UUID.randomUUID().toString().replace("-", "").substring(0, 8).toUpperCase();
        String digits = String.format("%08d", Math.floorMod(UUID.randomUUID().getLeastSignificantBits(), 100_000_000L));
        String teamA = "T7" + digits;
        String teamB = "T8" + digits;
        lead = "MDL" + tag;
        member = "MDM" + tag;
        other = "MDO" + tag;

        jdbcTemplate.update("INSERT INTO team (id, name) VALUES (?, ?), (?, ?)",
                teamA, "알파팀-" + tag, teamB, "베타팀-" + tag);
        seedEmployee(lead, teamA);
        seedEmployee(member, teamA);
        seedEmployee(other, teamB);
        jdbcTemplate.update("UPDATE team SET leader_employee_id = ? WHERE id = ?", lead, teamA);

        long uploader = createUser(Role.HR, null).id();
        memberMarkdown = "# 이팀원 경력 " + tag + "\n\n- 프로젝트 A\n";
        memberFileId = seedProfileFile(member, uploader, 2, true, memberMarkdown);
        // 이전 버전(비활성)은 반환하지 않는다.
        seedProfileFile(member, uploader, 1, false, "# 예전 버전\n");
        seedProfileFile(other, uploader, 1, true, "# 박타팀 경력\n");
    }

    @Test
    void 미인증_요청은_401() throws Exception {
        mockMvc.perform(get("/api/v1/employees/{id}/profile", member))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void HR과_PM은_전사_구성원의_승인_MD를_조회한다() throws Exception {
        for (Role role : new Role[] {Role.HR, Role.PM}) {
            String token = bearer(createUser(role, null));
            request(token, member)
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.employeeId").value(member))
                    .andExpect(jsonPath("$.fileId").value(memberFileId))
                    .andExpect(jsonPath("$.sha256").value(sha256(memberMarkdown)))
                    .andExpect(jsonPath("$.markdown").value(memberMarkdown))
                    .andExpect(jsonPath("$.updatedAt").isNotEmpty());
            request(token, other).andExpect(status().isOk());
        }
    }

    @Test
    void 팀장은_팀원과_본인만_조회하고_다른_팀은_403() throws Exception {
        String token = bearer(createUser(Role.TEAM_LEAD, lead));
        request(token, member)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.markdown").value(memberMarkdown));
        // 본인은 승인본이 없으면 markdown이 비어 있다.
        request(token, lead)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.employeeId").value(lead))
                .andExpect(jsonPath("$.fileId").isEmpty())
                .andExpect(jsonPath("$.markdown").isEmpty());
        request(token, other)
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("AUTH_FORBIDDEN"));
    }

    @Test
    void 직원은_본인만_조회하고_다른_사람은_403() throws Exception {
        String token = bearer(createUser(Role.EMPLOYEE, member));
        request(token, member)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.markdown").value(memberMarkdown));
        request(token, lead).andExpect(status().isForbidden());
        request(token, other).andExpect(status().isForbidden());
    }

    @Test
    void 없는_구성원은_404() throws Exception {
        request(bearer(createUser(Role.HR, null)), "NOPE" + UUID.randomUUID().toString().substring(0, 6))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("EMPLOYEE_NOT_FOUND"));
    }

    private ResultActions request(String token, String employeeId) throws Exception {
        return mockMvc.perform(get("/api/v1/employees/{id}/profile", employeeId)
                .header(HttpHeaders.AUTHORIZATION, token));
    }

    private void seedEmployee(String id, String teamId) {
        jdbcTemplate.update("INSERT INTO employee (id, display_name, current_team_id) VALUES (?, ?, ?)", id, id, teamId);
        jdbcTemplate.update("""
                INSERT INTO organization_membership (id, employee_id, team_id, start_date, is_current, is_primary, is_active)
                VALUES (?, ?, ?, DATE '2024-01-01', TRUE, TRUE, TRUE)
                """, "om-" + UUID.randomUUID().toString().substring(0, 12), id, teamId);
    }

    private String seedProfileFile(String employeeId, long uploadedBy, int version, boolean isActive, String markdown)
            throws Exception {
        String fileId = "file-md-" + UUID.randomUUID().toString().replace("-", "");
        String storagePath = storage.save(employeeId, fileId, markdown.getBytes(StandardCharsets.UTF_8));
        jdbcTemplate.update("""
                INSERT INTO profile_file (
                    id, employee_id, input_kind, file_name, storage_path,
                    sha256, version, status, is_active, uploaded_by
                )
                VALUES (?, ?, 'MARKDOWN', 'profile.md', ?, ?, ?, 'COMPLETED', ?, ?)
                """, fileId, employeeId, storagePath, sha256(markdown), version, isActive, uploadedBy);
        return fileId;
    }

    private User createUser(Role role, String employeeId) {
        String suffix = UUID.randomUUID().toString().substring(0, 8);
        return userRepository.insert(role.name().toLowerCase() + "-md-" + suffix + "@sk.com",
                "bcrypt-hash", role.name() + suffix, role, employeeId);
    }

    private String bearer(User user) {
        return "Bearer " + accessTokenIssuer.issue(user);
    }

    private static String sha256(String text) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8)));
    }
}
