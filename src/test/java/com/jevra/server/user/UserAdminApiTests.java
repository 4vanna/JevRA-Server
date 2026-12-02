package com.jevra.server.user;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import com.jevra.server.TestcontainersConfiguration;
import com.jevra.server.auth.AccessTokenIssuer;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.ResultActions;

/** 내 정보 소속 팀, HR 사용자 목록·수정·삭제, 삭제 계정 차단 (#79, JEV-155). */
@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
class UserAdminApiTests {

    private static final String PASSWORD = "password123";

    @Autowired
    MockMvc mockMvc;

    @Autowired
    UserRepository userRepository;

    @Autowired
    AccessTokenIssuer accessTokenIssuer;

    @Autowired
    PasswordEncoder passwordEncoder;

    @Autowired
    JwtDecoder jwtDecoder;

    @Autowired
    JdbcClient jdbcClient;

    // ---------- 내 정보 ----------

    @Test
    void 내정보에_HR이_지정한_현재_팀이_들어가고_미배정이면_null이다() throws Exception {
        User member = user(Role.EMPLOYEE, uniqueId("ME_"));
        User unlinked = user(Role.PM, null);

        me(member).andExpect(status().isOk()).andExpect(jsonPath("$.team").isEmpty());

        patchUser(hr(), member.id(), "{\"teamId\": \"T001\"}").andExpect(status().isOk());

        me(member).andExpect(status().isOk())
                .andExpect(jsonPath("$.employeeId").value(member.employeeId()))
                .andExpect(jsonPath("$.team.id").value("T001"))
                .andExpect(jsonPath("$.team.name").value(teamName("T001")));
        me(unlinked).andExpect(status().isOk()).andExpect(jsonPath("$.team").isEmpty());

        // 로그인 응답의 사용자 정보에도 같은 팀이 들어간다.
        login(member.email()).andExpect(status().isOk()).andExpect(jsonPath("$.user.team.id").value("T001"));
    }

    // ---------- 권한 ----------

    @Test
    void HR이_아니면_사용자_관리_API는_403이다() throws Exception {
        User target = user(Role.EMPLOYEE, uniqueId("T_"));
        for (Role role : List.of(Role.EMPLOYEE, Role.TEAM_LEAD, Role.PM)) {
            String token = bearer(user(role, uniqueId("R_")));
            mockMvc.perform(get("/api/v1/admin/users").header(HttpHeaders.AUTHORIZATION, token))
                    .andExpect(status().isForbidden());
            patchUser(token, target.id(), "{\"position\": \"책임\"}").andExpect(status().isForbidden());
            mockMvc.perform(delete("/api/v1/admin/users/" + target.id()).header(HttpHeaders.AUTHORIZATION, token))
                    .andExpect(status().isForbidden());
        }
        mockMvc.perform(get("/api/v1/admin/users")).andExpect(status().isUnauthorized());
    }

    // ---------- 목록 ----------

    @Test
    void HR은_이름_역할_팀으로_걸러_활성_사용자_목록을_본다() throws Exception {
        String hr = hr();
        String tag = "lst" + UUID.randomUUID().toString().substring(0, 6);
        User lead = user(Role.TEAM_LEAD, uniqueId("L_"), tag + "-lead");
        User member = user(Role.EMPLOYEE, uniqueId("M_"), tag + "-member");
        User gone = user(Role.EMPLOYEE, uniqueId("G_"), tag + "-gone");
        patchUser(hr, member.id(), "{\"teamId\": \"T002\", \"jobId\": \"J05\", \"position\": \"선임\"}").andExpect(status().isOk());
        deleteUser(hr, gone.id()).andExpect(status().isNoContent());

        list(hr, "q=" + tag)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalElements").value(2))
                .andExpect(jsonPath("$.items[*].userId").value(org.hamcrest.Matchers.contains(
                        lead.id().intValue(), member.id().intValue())));
        list(hr, "q=" + tag + "&role=TEAM_LEAD")
                .andExpect(jsonPath("$.totalElements").value(1))
                .andExpect(jsonPath("$.items[0].email").value(lead.email()));
        list(hr, "q=" + tag + "&teamId=T002")
                .andExpect(jsonPath("$.totalElements").value(1))
                .andExpect(jsonPath("$.items[0].employeeId").value(member.employeeId()))
                .andExpect(jsonPath("$.items[0].team.id").value("T002"))
                .andExpect(jsonPath("$.items[0].job.id").value("J05"))
                .andExpect(jsonPath("$.items[0].job.name").isNotEmpty())
                .andExpect(jsonPath("$.items[0].position").value("선임"))
                .andExpect(jsonPath("$.items[0].passwordHash").doesNotExist());
        list(hr, "q=" + member.employeeId()).andExpect(jsonPath("$.totalElements").value(1));
        list(hr, "q=" + tag + "&size=1&page=1")
                .andExpect(jsonPath("$.items[0].userId").value(member.id().intValue()))
                .andExpect(jsonPath("$.page").value(1))
                .andExpect(jsonPath("$.size").value(1));
        list(hr, "size=101").andExpect(status().isBadRequest());
        list(hr, "role=BOSS").andExpect(status().isBadRequest());
    }

    // ---------- 수정 ----------

    @Test
    void 팀을_바꾸면_소속_이력이_남고_직무와_직책이_저장된다() throws Exception {
        String hr = hr();
        User member = user(Role.EMPLOYEE, uniqueId("MV_"));
        String emp = member.employeeId();

        patchUser(hr, member.id(), "{\"teamId\": \"T001\", \"jobId\": \"J05\", \"position\": \"선임\"}")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.team.id").value("T001"))
                .andExpect(jsonPath("$.job.id").value("J05"))
                .andExpect(jsonPath("$.position").value("선임"));
        // 직원 명단에 없던 구성원은 계정 이름으로 만들어진다.
        assertThat(jdbcClient.sql("SELECT display_name FROM employee WHERE id = ?").param(emp).query(String.class).single())
                .isEqualTo(member.name());

        patchUser(hr, member.id(), "{\"teamId\": \"T002\"}").andExpect(status().isOk())
                .andExpect(jsonPath("$.team.id").value("T002"))
                .andExpect(jsonPath("$.job.id").value("J05"));          // 보내지 않은 칸은 그대로
        patchUser(hr, member.id(), "{\"teamId\": \"T002\"}").andExpect(status().isOk());   // 같은 팀이면 이력 추가 없음

        List<String> history = jdbcClient.sql("""
                        SELECT team_id || ':' || is_current || ':' || (end_date IS NOT NULL)
                        FROM organization_membership WHERE employee_id = ? ORDER BY start_date, is_current
                        """)
                .param(emp).query(String.class).list();
        assertThat(history).containsExactly("T001:false:true", "T002:true:false");

        // 빈 문자열은 지정 해제
        patchUser(hr, member.id(), "{\"teamId\": \"\", \"jobId\": \"\", \"position\": \"\"}")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.team").isEmpty())
                .andExpect(jsonPath("$.job").isEmpty())
                .andExpect(jsonPath("$.position").isEmpty());
        assertThat(jdbcClient.sql("SELECT COUNT(*) FROM organization_membership WHERE employee_id = ? AND is_current")
                .param(emp).query(Integer.class).single()).isZero();
    }

    @Test
    void 팀장으로_바꾸면서_팀을_주면_그_팀의_팀장이_바뀐다() throws Exception {
        String hr = hr();
        String team = newTeam();
        User first = user(Role.EMPLOYEE, uniqueId("TL1_"));
        User second = user(Role.EMPLOYEE, uniqueId("TL2_"));

        patchUser(hr, first.id(), "{\"role\": \"TEAM_LEAD\", \"teamId\": \"%s\"}".formatted(team))
                .andExpect(status().isOk()).andExpect(jsonPath("$.role").value("TEAM_LEAD"));
        assertThat(leaderOf(team)).isEqualTo(first.employeeId());

        // 다른 사람이 팀장이 되면 기존 팀장은 해제된다.
        patchUser(hr, second.id(), "{\"role\": \"TEAM_LEAD\", \"teamId\": \"%s\"}".formatted(team)).andExpect(status().isOk());
        assertThat(leaderOf(team)).isEqualTo(second.employeeId());

        // 팀장이 아니게 되면 맡던 팀의 팀장 지정도 해제된다.
        patchUser(hr, second.id(), "{\"role\": \"EMPLOYEE\"}").andExpect(status().isOk());
        assertThat(leaderOf(team)).isNull();
    }

    @Test
    void 잘못된_수정_요청은_400_없는_사용자는_404다() throws Exception {
        User hrUser = user(Role.HR, uniqueId("HR_"));
        String hr = bearer(hrUser);
        User member = user(Role.EMPLOYEE, uniqueId("BAD_"));
        User unlinked = user(Role.PM, null);

        patchUser(hr, member.id(), "{\"teamId\": \"T99999\"}")
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("TEAM_NOT_FOUND"));
        patchUser(hr, member.id(), "{\"jobId\": \"J99\"}")
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("JOB_NOT_FOUND"));
        patchUser(hr, member.id(), "{\"position\": \"%s\"}".formatted("가".repeat(51)))
                .andExpect(status().isBadRequest());
        patchUser(hr, unlinked.id(), "{\"teamId\": \"T001\"}")
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("USER_EMPLOYEE_NOT_LINKED"));
        patchUser(hr, unlinked.id(), "{\"role\": \"HR\"}").andExpect(status().isOk());   // 역할만이면 미연결도 가능
        patchUser(hr, hrUser.id(), "{\"role\": \"EMPLOYEE\"}")
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("CANNOT_CHANGE_OWN_ROLE"));
        patchUser(hr, 999_999_999L, "{\"position\": \"책임\"}")
                .andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("USER_NOT_FOUND"));

        // 실패한 요청은 아무것도 바꾸지 않는다 (팀 없음 → 직원 행도 안 생김)
        assertThat(jdbcClient.sql("SELECT COUNT(*) FROM employee WHERE id = ?")
                .param(member.employeeId()).query(Integer.class).single()).isZero();
    }

    @Test
    void 역할_변경은_다음_토큰_재발급_때_반영된다() throws Exception {
        User member = user(Role.EMPLOYEE, uniqueId("RL_"));
        MvcResult login = login(member.email()).andExpect(status().isOk()).andReturn();

        patchUser(hr(), member.id(), "{\"role\": \"TEAM_LEAD\"}").andExpect(status().isOk());

        assertThat(roleClaim(read(login, "$.accessToken"))).isEqualTo("EMPLOYEE");      // 이미 받은 토큰은 그대로
        MvcResult refreshed = refresh(read(login, "$.refreshToken")).andExpect(status().isOk()).andReturn();
        assertThat(roleClaim(read(refreshed, "$.accessToken"))).isEqualTo("TEAM_LEAD");
        assertThat(read(refreshed, "$.user.role")).isEqualTo("TEAM_LEAD");
    }

    // ---------- 삭제 ----------

    @Test
    void 삭제하면_목록에서_빠지고_로그인과_재발급이_막힌다() throws Exception {
        User hrUser = user(Role.HR, uniqueId("HD_"));
        String hr = bearer(hrUser);
        User member = user(Role.EMPLOYEE, uniqueId("DEL_"));
        MvcResult login = login(member.email()).andExpect(status().isOk()).andReturn();
        String access = "Bearer " + read(login, "$.accessToken");

        deleteUser(hr, member.id()).andExpect(status().isNoContent());

        login(member.email()).andExpect(status().isUnauthorized());
        refresh(read(login, "$.refreshToken")).andExpect(status().isUnauthorized());
        mockMvc.perform(get("/api/v1/users/me").header(HttpHeaders.AUTHORIZATION, access))
                .andExpect(status().isUnauthorized());
        list(hr, "q=" + member.employeeId()).andExpect(jsonPath("$.totalElements").value(0));
        patchUser(hr, member.id(), "{\"position\": \"책임\"}").andExpect(status().isNotFound());
        assertThat(jdbcClient.sql("SELECT deleted_at IS NOT NULL FROM users WHERE id = ?")
                .param(member.id()).query(Boolean.class).single()).isTrue();

        deleteUser(hr, member.id()).andExpect(status().isNoContent());                 // 다시 삭제해도 204
        deleteUser(hr, hrUser.id())
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("CANNOT_DELETE_SELF"));
        deleteUser(hr, 999_999_999L).andExpect(status().isNotFound());
    }

    @Test
    void 팀장_계정을_삭제하면_담당_팀의_팀장_지정도_해제된다() throws Exception {
        String hr = hr();
        String team = newTeam();
        User lead = user(Role.EMPLOYEE, uniqueId("TLD_"));

        patchUser(hr, lead.id(), "{\"role\": \"TEAM_LEAD\", \"teamId\": \"%s\"}".formatted(team))
                .andExpect(status().isOk());
        assertThat(leaderOf(team)).isEqualTo(lead.employeeId());

        deleteUser(hr, lead.id()).andExpect(status().isNoContent());

        assertThat(leaderOf(team)).isNull();
    }

    @Test
    void 강등되거나_삭제된_HR은_남은_Access_토큰으로_관리_API를_호출할_수_없다() throws Exception {
        String activeHr = hr();
        User demotedHr = user(Role.HR, uniqueId("DH_"));
        String demotedToken = bearer(demotedHr);
        User deletedHr = user(Role.HR, uniqueId("XH_"));
        String deletedToken = bearer(deletedHr);
        User target = user(Role.EMPLOYEE, uniqueId("TG_"));

        patchUser(activeHr, demotedHr.id(), "{\"role\": \"EMPLOYEE\"}").andExpect(status().isOk());
        deleteUser(activeHr, deletedHr.id()).andExpect(status().isNoContent());

        for (String staleToken : List.of(demotedToken, deletedToken)) {
            list(staleToken, "").andExpect(status().isForbidden())
                    .andExpect(jsonPath("$.code").value("HR_REQUIRED"));
            patchUser(staleToken, target.id(), "{\"position\": \"책임\"}").andExpect(status().isForbidden())
                    .andExpect(jsonPath("$.code").value("HR_REQUIRED"));
            deleteUser(staleToken, target.id()).andExpect(status().isForbidden())
                    .andExpect(jsonPath("$.code").value("HR_REQUIRED"));
        }
    }

    // ---------- 도우미 ----------

    private User user(Role role, String employeeId) {
        return user(role, employeeId, role.name() + "-" + UUID.randomUUID().toString().substring(0, 6));
    }

    private User user(Role role, String employeeId, String name) {
        String email = "admin-" + UUID.randomUUID().toString().substring(0, 12) + "@sk.com";
        return userRepository.insert(email, passwordEncoder.encode(PASSWORD), name, role, employeeId);
    }

    private String hr() {
        return bearer(user(Role.HR, null));
    }

    private String bearer(User user) {
        return "Bearer " + accessTokenIssuer.issue(user);
    }

    private static String uniqueId(String prefix) {
        return prefix + UUID.randomUUID().toString().substring(0, 8);
    }

    private String newTeam() {
        String id = "T9" + (100_000 + (int) (Math.random() * 800_000));
        jdbcClient.sql("INSERT INTO team (id, name) VALUES (?, ?)").params(id, "테스트팀-" + id).update();
        return id;
    }

    private String teamName(String teamId) {
        return jdbcClient.sql("SELECT name FROM team WHERE id = ?").param(teamId).query(String.class).single();
    }

    private String leaderOf(String teamId) {
        // 팀장이 없으면 null (single()은 null 값을 허용하지 않아 목록으로 읽는다)
        return jdbcClient.sql("SELECT leader_employee_id FROM team WHERE id = ?").param(teamId)
                .query((rs, rowNum) -> rs.getString(1)).list().get(0);
    }

    private String roleClaim(String accessToken) {
        return jwtDecoder.decode(accessToken).getClaimAsString("role");
    }

    private ResultActions me(User user) throws Exception {
        return mockMvc.perform(get("/api/v1/users/me").header(HttpHeaders.AUTHORIZATION, bearer(user)));
    }

    private ResultActions list(String token, String query) throws Exception {
        return mockMvc.perform(get("/api/v1/admin/users?" + query).header(HttpHeaders.AUTHORIZATION, token));
    }

    private ResultActions patchUser(String token, long userId, String body) throws Exception {
        return mockMvc.perform(patch("/api/v1/admin/users/" + userId)
                .header(HttpHeaders.AUTHORIZATION, token)
                .contentType(MediaType.APPLICATION_JSON)
                .content(body));
    }

    private ResultActions deleteUser(String token, long userId) throws Exception {
        return mockMvc.perform(delete("/api/v1/admin/users/" + userId).header(HttpHeaders.AUTHORIZATION, token));
    }

    private ResultActions login(String email) throws Exception {
        return mockMvc.perform(post("/api/v1/auth/login")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"email\": \"%s\", \"password\": \"%s\"}".formatted(email, PASSWORD)));
    }

    private ResultActions refresh(String refreshToken) throws Exception {
        return mockMvc.perform(post("/api/v1/auth/refresh")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"refreshToken\": \"%s\"}".formatted(refreshToken)));
    }

    private static String read(MvcResult result, String path) throws Exception {
        return JsonPath.read(result.getResponse().getContentAsString(), path);
    }
}
