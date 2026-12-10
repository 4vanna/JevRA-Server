package com.jevra.server.auth.slack;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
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
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

/** Slack OIDC 로그인 및 HR 사용자 사전 등록 통합 테스트 (#166, JEV-239). */
@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
@TestPropertySource(properties = {
        "jevra.auth.slack.enabled=true",
        "jevra.auth.slack.client-id=slack-client-id",
        "jevra.auth.slack.client-secret=slack-client-secret",
        "jevra.auth.slack.allowed-team-id=T01ALLOWED",
        "jevra.auth.slack.allowed-redirect-uris=http://localhost:5173/auth/slack/callback",
        "springdoc.api-docs.enabled=true",
        "jevra.swagger.auth-enabled=true"
})
class SlackAuthApiTests {

    private static final String REDIRECT_URI = "http://localhost:5173/auth/slack/callback";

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

    @MockitoBean
    SlackOidcClient slackOidcClient;

    @Test
    void slack_config_공개_조회시_활성화_정보를_반환한다() throws Exception {
        mockMvc.perform(get("/api/v1/auth/slack/config"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.enabled").value(true))
                .andExpect(jsonPath("$.clientId").value("slack-client-id"))
                .andExpect(jsonPath("$.teamId").value("T01ALLOWED"));
    }

    @Test
    void HR이_사전등록한_외부도메인_계정은_Slack_최초로그인_연동과_이메일변경_재로그인_Refresh가_동작하고_비밀번호_및_Swagger로그인은_차단된다()
            throws Exception {
        String hrBearer = bearer(createHrUser());
        String email = "slack-" + UUID.randomUUID() + "@partner.io";
        String slackUserId = "U" + UUID.randomUUID().toString().replace("-", "").substring(0, 10);

        MvcResult created = mockMvc.perform(post("/api/v1/admin/users")
                        .header(HttpHeaders.AUTHORIZATION, hrBearer)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "email": "%s",
                                  "name": "김슬랙",
                                  "role": "TEAM_LEAD",
                                  "teamId": "T001",
                                  "jobId": "J05",
                                  "position": "팀장"
                                }
                                """.formatted(email.toUpperCase())))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.email").value(email))
                .andExpect(jsonPath("$.role").value("TEAM_LEAD"))
                .andExpect(jsonPath("$.employeeId").value(org.hamcrest.Matchers.matchesPattern("^V[1-9][0-9]{2,}$")))
                .andExpect(jsonPath("$.team.id").value("T001"))
                .andExpect(jsonPath("$.job.id").value("J05"))
                .andExpect(jsonPath("$.position").value("팀장"))
                .andReturn();

        Number userId = JsonPath.read(created.getResponse().getContentAsString(), "$.userId");
        String employeeId = JsonPath.read(created.getResponse().getContentAsString(), "$.employeeId");
        String teamLeader = jdbcClient.sql("SELECT leader_employee_id FROM team WHERE id = 'T001'")
                .query(String.class).single();
        assertThat(teamLeader).isEqualTo(employeeId);

        // 비밀번호가 없으므로 일반 로그인과 Swagger Basic Auth 모두 차단된다.
        mockMvc.perform(post("/api/v1/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"email": "%s", "password": "password123"}
                                """.formatted(email)))
                .andExpect(status().isUnauthorized());

        String basic = HttpHeaders.encodeBasicAuth(email, "password123", java.nio.charset.StandardCharsets.UTF_8);
        mockMvc.perform(get("/v3/api-docs").header(HttpHeaders.AUTHORIZATION, "Basic " + basic))
                .andExpect(status().isUnauthorized());

        // 최초 Slack 로그인 -> slack_team_id / slack_user_id 저장 및 기존 HS256 JWT 발급
        when(slackOidcClient.exchangeAndVerify(eq("code-1"), eq(REDIRECT_URI), eq("nonce-1")))
                .thenReturn(new SlackIdentity("T01ALLOWED", slackUserId, email.toUpperCase(), true, "김슬랙"));

        MvcResult firstLogin = mockMvc.perform(post("/api/v1/auth/slack")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"code": "code-1", "redirectUri": "%s", "nonce": "nonce-1"}
                                """.formatted(REDIRECT_URI)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.tokenType").value("Bearer"))
                .andExpect(jsonPath("$.user.email").value(email))
                .andExpect(jsonPath("$.user.role").value("TEAM_LEAD"))
                .andExpect(jsonPath("$.user.employeeId").value(employeeId))
                .andExpect(jsonPath("$.user.team.id").value("T001"))
                .andReturn();

        String accessToken = JsonPath.read(firstLogin.getResponse().getContentAsString(), "$.accessToken");
        String refreshToken = JsonPath.read(firstLogin.getResponse().getContentAsString(), "$.refreshToken");

        Jwt decoded = jwtDecoder.decode(accessToken);
        assertThat(decoded.getSubject()).isEqualTo(String.valueOf(userId.longValue()));
        assertThat(decoded.getClaimAsString("email")).isEqualTo(email);
        assertThat(decoded.getClaimAsString("role")).isEqualTo("TEAM_LEAD");
        assertThat(decoded.getClaimAsString("employeeId")).isEqualTo(employeeId);

        User stored = userRepository.findById(userId.longValue()).orElseThrow();
        assertThat(stored.passwordHash()).isNull();
        assertThat(stored.slackTeamId()).isEqualTo("T01ALLOWED");
        assertThat(stored.slackUserId()).isEqualTo(slackUserId);

        // Refresh 회전 정상 동작
        mockMvc.perform(post("/api/v1/auth/refresh")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"refreshToken": "%s"}
                                """.formatted(refreshToken)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.accessToken").isNotEmpty());

        // 이후 Slack 이메일이 바뀌어도 (slack_team_id, slack_user_id)로 재로그인 성공
        when(slackOidcClient.exchangeAndVerify(eq("code-2"), eq(REDIRECT_URI), any()))
                .thenReturn(new SlackIdentity("T01ALLOWED", slackUserId, "renamed-" + email, true, "김슬랙"));

        mockMvc.perform(post("/api/v1/auth/slack")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"code": "code-2", "redirectUri": "%s", "nonce": "nonce-x"}
                                """.formatted(REDIRECT_URI)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.user.email").value(email));
    }

    @Test
    void 미등록_이메일은_403_비활성_계정은_401_다른_SlackID_충돌은_409를_반환한다() throws Exception {
        String hrBearer = bearer(createHrUser());

        // 1) 미등록 이메일 -> 403
        when(slackOidcClient.exchangeAndVerify(eq("code-unreg"), eq(REDIRECT_URI), any()))
                .thenReturn(new SlackIdentity("T01ALLOWED", "U_UNREG_" + shortId(), "missing-" + shortId() + "@sk.com", true, "미등록"));
        mockMvc.perform(post("/api/v1/auth/slack")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"code": "code-unreg", "redirectUri": "%s", "nonce": "nonce-x"}
                                """.formatted(REDIRECT_URI)))
                .andExpect(status().isForbidden());

        // 2) 이미 다른 Slack 계정이 연결된 이메일 -> 409
        String email = "conflict-" + shortId() + "@sk.com";
        User preRegistered = userRepository.insert(email, null, "충돌대상", Role.EMPLOYEE, null);
        userRepository.linkSlackIdentity(preRegistered.id(), "T01ALLOWED", "U_FIRST_" + shortId());

        when(slackOidcClient.exchangeAndVerify(eq("code-conflict"), eq(REDIRECT_URI), any()))
                .thenReturn(new SlackIdentity("T01ALLOWED", "U_SECOND_" + shortId(), email, true, "충돌대상"));
        mockMvc.perform(post("/api/v1/auth/slack")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"code": "code-conflict", "redirectUri": "%s", "nonce": "nonce-x"}
                                """.formatted(REDIRECT_URI)))
                .andExpect(status().isConflict());

        // 3) 소프트 삭제된 계정 (연동 전/후 모두) -> 401
        mockMvc.perform(delete("/api/v1/admin/users/" + preRegistered.id())
                        .header(HttpHeaders.AUTHORIZATION, hrBearer))
                .andExpect(status().isNoContent());

        when(slackOidcClient.exchangeAndVerify(eq("code-deleted-linked"), eq(REDIRECT_URI), any()))
                .thenReturn(new SlackIdentity(
                        "T01ALLOWED",
                        userRepository.findById(preRegistered.id()).orElseThrow().slackUserId(),
                        email,
                        true,
                        "충돌대상"));
        mockMvc.perform(post("/api/v1/auth/slack")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"code": "code-deleted-linked", "redirectUri": "%s", "nonce": "nonce-x"}
                                """.formatted(REDIRECT_URI)))
                .andExpect(status().isUnauthorized());

        String deletedUnlinkedEmail = "del-" + shortId() + "@sk.com";
        User deletedUnlinked = userRepository.insert(deletedUnlinkedEmail, null, "삭제됨", Role.EMPLOYEE, null);
        mockMvc.perform(delete("/api/v1/admin/users/" + deletedUnlinked.id())
                        .header(HttpHeaders.AUTHORIZATION, hrBearer))
                .andExpect(status().isNoContent());

        when(slackOidcClient.exchangeAndVerify(eq("code-deleted-unlinked"), eq(REDIRECT_URI), any()))
                .thenReturn(new SlackIdentity("T01ALLOWED", "U_DEL_" + shortId(), deletedUnlinkedEmail, true, "삭제됨"));
        mockMvc.perform(post("/api/v1/auth/slack")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"code": "code-deleted-unlinked", "redirectUri": "%s", "nonce": "nonce-x"}
                                """.formatted(REDIRECT_URI)))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void nonce가_없거나_비어_있으면_Slack_호출_없이_400을_반환한다() throws Exception {
        // 가로챈 인가 코드만으로는 로그인할 수 없다 (#183)
        mockMvc.perform(post("/api/v1/auth/slack")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"code": "code-no-nonce", "redirectUri": "%s"}
                                """.formatted(REDIRECT_URI)))
                .andExpect(status().isBadRequest());
        mockMvc.perform(post("/api/v1/auth/slack")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"code": "code-blank-nonce", "redirectUri": "%s", "nonce": "  "}
                                """.formatted(REDIRECT_URI)))
                .andExpect(status().isBadRequest());
        verifyNoInteractions(slackOidcClient);
    }

    @Test
    void 미인증_이메일_비허용_워크스페이스_비허용_redirectUri를_차단한다() throws Exception {
        // 비허용 redirectUri -> 400 (외부 Slack 호출 없음)
        mockMvc.perform(post("/api/v1/auth/slack")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"code": "code-bad-uri", "redirectUri": "https://evil.example/callback", "nonce": "nonce-x"}
                                """))
                .andExpect(status().isBadRequest());
        verifyNoInteractions(slackOidcClient);

        // email_verified=false -> 401
        when(slackOidcClient.exchangeAndVerify(eq("code-unverified"), eq(REDIRECT_URI), any()))
                .thenReturn(new SlackIdentity("T01ALLOWED", "U_NV_" + shortId(), "nv@sk.com", false, "미인증"));
        mockMvc.perform(post("/api/v1/auth/slack")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"code": "code-unverified", "redirectUri": "%s", "nonce": "nonce-x"}
                                """.formatted(REDIRECT_URI)))
                .andExpect(status().isUnauthorized());

        // 다른 team_id -> 403
        when(slackOidcClient.exchangeAndVerify(eq("code-bad-team"), eq(REDIRECT_URI), any()))
                .thenReturn(new SlackIdentity("T99OTHER", "U_OT_" + shortId(), "ot@sk.com", true, "외부"));
        mockMvc.perform(post("/api/v1/auth/slack")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"code": "code-bad-team", "redirectUri": "%s", "nonce": "nonce-x"}
                                """.formatted(REDIRECT_URI)))
                .andExpect(status().isForbidden());
    }

    @Test
    void HR이_아닌_사용자는_사전등록_불가하고_중복_이메일_사번은_409다() throws Exception {
        User pm = userRepository.insert("pm-" + shortId() + "@sk.com", passwordEncoder.encode("password123"), "PM", Role.PM, null);
        mockMvc.perform(post("/api/v1/admin/users")
                        .header(HttpHeaders.AUTHORIZATION, bearer(pm))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"email": "new@partner.io", "name": "신규", "role": "EMPLOYEE"}
                                """))
                .andExpect(status().isForbidden());

        String hrBearer = bearer(createHrUser());
        String email = "dup-" + shortId() + "@partner.io";
        String empId = "S_" + shortId();

        mockMvc.perform(post("/api/v1/admin/users")
                        .header(HttpHeaders.AUTHORIZATION, hrBearer)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"email": "%s", "name": "첫째", "role": "EMPLOYEE", "employeeId": "%s"}
                                """.formatted(email, empId)))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.employeeId").value(empId));
        // 팀·직무·직책 없이 사번만 지정해도 구성원 행이 생겨야 경력 제출(EMPLOYEE_NOT_FOUND 방지)이 가능하다.
        assertThat(jdbcClient.sql("SELECT display_name FROM employee WHERE id = ?")
                .param(empId).query(String.class).optional()).contains("첫째");

        mockMvc.perform(post("/api/v1/admin/users")
                        .header(HttpHeaders.AUTHORIZATION, hrBearer)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"email": "%s", "name": "둘째", "role": "EMPLOYEE"}
                                """.formatted(email)))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("EMAIL_ALREADY_EXISTS"));

        mockMvc.perform(post("/api/v1/admin/users")
                        .header(HttpHeaders.AUTHORIZATION, hrBearer)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"email": "other-%s@partner.io", "name": "셋째", "role": "EMPLOYEE", "employeeId": "%s"}
                                """.formatted(shortId(), empId)))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("EMPLOYEE_ID_ALREADY_LINKED"));
    }

    private User createHrUser() {
        return userRepository.insert(
                "hr-" + shortId() + "@sk.com",
                passwordEncoder.encode("password123"),
                "인사담당",
                Role.HR,
                null);
    }

    private String bearer(User user) {
        return "Bearer " + accessTokenIssuer.issue(user);
    }

    private static String shortId() {
        return UUID.randomUUID().toString().replace("-", "").substring(0, 8);
    }
}
