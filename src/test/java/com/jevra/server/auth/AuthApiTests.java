package com.jevra.server.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.options;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import com.jevra.server.TestcontainersConfiguration;
import com.jevra.server.auth.dto.SignupRequest;
import com.jevra.server.user.Role;
import com.jevra.server.user.User;
import com.jevra.server.user.UserRepository;
import java.util.Optional;
import java.util.UUID;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.transaction.support.TransactionSynchronizationManager;

@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
class AuthApiTests {

    @Autowired
    MockMvc mockMvc;

    @Autowired
    JwtDecoder jwtDecoder;

    @Autowired
    JdbcClient jdbcClient;

    @Autowired
    RefreshTokenRepository refreshTokenRepository;

    @Autowired
    AccessTokenIssuer accessTokenIssuer;

    @Autowired
    PasswordEncoder passwordEncoder;

    @Autowired
    AuthProperties authProperties;

    @Autowired
    DataSource dataSource;

    // ---------- 회원가입 ----------

    @Test
    void sk_com_이메일이면_인증없이_가입하고_로그인하면_토큰이_발급된다() throws Exception {
        String email = uniqueEmail();

        // 가입 응답에는 토큰이 없다.
        signup(email, "password123", "HR")
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.email").value(email))
                .andExpect(jsonPath("$.role").value("HR"))
                .andExpect(jsonPath("$.accessToken").doesNotExist());

        MvcResult login = login(email.toUpperCase(), "password123")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.tokenType").value("Bearer"))
                .andReturn();
        String accessToken = read(login, "$.accessToken");

        mockMvc.perform(get("/api/v1/users/me").header(HttpHeaders.AUTHORIZATION, "Bearer " + accessToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.email").value(email))
                .andExpect(jsonPath("$.role").value("HR"));
    }

    @Test
    void sk_com이_아닌_도메인은_가입할수없다() throws Exception {
        signup("user-" + UUID.randomUUID() + "@gmail.com", "password123", "PM").andExpect(status().isBadRequest());
        signup("user-" + UUID.randomUUID() + "@example.com", "password123", "PM").andExpect(status().isBadRequest());
        // 하위 도메인이나 비슷한 이름도 막는다.
        signup("user-" + UUID.randomUUID() + "@mail.sk.com", "password123", "PM").andExpect(status().isBadRequest());
        signup("user-" + UUID.randomUUID() + "@notsk.com", "password123", "PM").andExpect(status().isBadRequest());
    }

    @Test
    void 대문자_도메인도_sk_com으로_가입된다() throws Exception {
        String local = "user-" + UUID.randomUUID();
        signup(local + "@SK.COM", "password123", "PM")
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.email").value(local + "@sk.com"));
    }

    @Test
    void 팀장으로_가입하면_토큰과_내정보에_팀장_역할이_담긴다() throws Exception {
        String email = uniqueEmail();
        signup(email, "password123", "TEAM_LEAD")
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.role").value("TEAM_LEAD"));
        String accessToken = read(login(email, "password123").andReturn(), "$.accessToken");

        mockMvc.perform(get("/api/v1/users/me").header(HttpHeaders.AUTHORIZATION, "Bearer " + accessToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.role").value("TEAM_LEAD"));
    }

    @Test
    void 일반_구성원_역할로_가입하면_토큰과_내정보에_EMPLOYEE_역할이_담긴다() throws Exception {
        String email = uniqueEmail();
        signup(email, "password123", "EMPLOYEE")
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.role").value("EMPLOYEE"))
                .andExpect(jsonPath("$.employeeId").isEmpty());

        String accessToken = read(login(email, "password123").andExpect(status().isOk()).andReturn(), "$.accessToken");
        Jwt jwt = jwtDecoder.decode(accessToken);
        assertThat(jwt.getClaimAsString("role")).isEqualTo("EMPLOYEE");
        assertThat(jwt.hasClaim("employeeId")).isFalse();

        mockMvc.perform(get("/api/v1/users/me").header(HttpHeaders.AUTHORIZATION, "Bearer " + accessToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.role").value("EMPLOYEE"))
                .andExpect(jsonPath("$.employeeId").isEmpty());
    }

    @Test
    void employeeId로_가입하면_응답과_Access_토큰과_내정보에_employeeId가_포함된다() throws Exception {
        String email = uniqueEmail();
        String employeeId = uniqueEmployeeId();

        signup(email, "password123", "EMPLOYEE", " " + employeeId + " ")
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.role").value("EMPLOYEE"))
                .andExpect(jsonPath("$.employeeId").value(employeeId));

        MvcResult loginResult = login(email, "password123")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.user.employeeId").value(employeeId))
                .andReturn();
        String accessToken = read(loginResult, "$.accessToken");

        Jwt jwt = jwtDecoder.decode(accessToken);
        assertThat(jwt.getClaimAsString("employeeId")).isEqualTo(employeeId);

        mockMvc.perform(get("/api/v1/users/me").header(HttpHeaders.AUTHORIZATION, "Bearer " + accessToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.employeeId").value(employeeId));
    }

    @Test
    void 같은_employeeId로_두_계정이_가입하면_409() throws Exception {
        String employeeId = uniqueEmployeeId();
        signup(uniqueEmail(), "password123", "EMPLOYEE", employeeId).andExpect(status().isCreated());
        signup(uniqueEmail(), "password456", "PM", employeeId).andExpect(status().isConflict());
    }

    @Test
    void employeeId가_비어있으면_null로_저장되고_여러_계정이_가입할수있다() throws Exception {
        signup(uniqueEmail(), "password123", "PM", "   ")
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.employeeId").isEmpty());
        signup(uniqueEmail(), "password123", "HR", "")
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.employeeId").isEmpty());
    }

    @Test
    void employeeId가_20자를_넘으면_400() throws Exception {
        signup(uniqueEmail(), "password123", "EMPLOYEE", "V".repeat(21))
                .andExpect(status().isBadRequest());
    }

    @Test
    void 없는_역할로_가입하면_400() throws Exception {
        signup(uniqueEmail(), "password123", "ADMIN").andExpect(status().isBadRequest());
    }

    @Test
    void 같은_이메일로_다시_가입하면_409() throws Exception {
        String email = uniqueEmail();
        signup(email, "password123", "PM").andExpect(status().isCreated());
        signup(email, "password456", "PM").andExpect(status().isConflict());
    }

    @Test
    void 입력값이_잘못되면_400() throws Exception {
        signup("not-an-email", "short", "PM").andExpect(status().isBadRequest());
    }

    // ---------- 제거된 기능 ----------

    @Test
    void 이메일_인증과_Google_로그인_경로는_없다() throws Exception {
        // 토큰이 필요한 경로로 바뀌었으므로 토큰 없이는 401, 토큰이 있으면 404.
        String accessToken = read(signupAndLogin(), "$.accessToken");
        for (String path : new String[] {
                "/api/v1/auth/email/send-code", "/api/v1/auth/email/verify", "/api/v1/auth/google"}) {
            mockMvc.perform(post(path).contentType(MediaType.APPLICATION_JSON).content("{}"))
                    .andExpect(status().isUnauthorized());
            mockMvc.perform(post(path)
                            .header(HttpHeaders.AUTHORIZATION, "Bearer " + accessToken)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{}"))
                    .andExpect(status().isNotFound());
        }
    }

    // ---------- 로그인·토큰 ----------

    @Test
    void 비밀번호가_틀리면_401() throws Exception {
        String email = uniqueEmail();
        signup(email, "password123", "PM").andExpect(status().isCreated());
        login(email, "wrong-password").andExpect(status().isUnauthorized());
    }

    @Test
    void 토큰_없이_보호된_API를_부르면_401() throws Exception {
        mockMvc.perform(get("/api/v1/users/me")).andExpect(status().isUnauthorized());
        mockMvc.perform(get("/api/v1/users/me").header(HttpHeaders.AUTHORIZATION, "Bearer invalid.token.value"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void 리프레시_토큰은_한번만_쓸수있고_재사용하면_모두_폐기된다() throws Exception {
        String first = read(signupAndLogin(), "$.refreshToken");

        MvcResult refreshed = refresh(first).andExpect(status().isOk()).andReturn();
        String second = read(refreshed, "$.refreshToken");

        // 이미 쓴 토큰을 다시 쓰면 실패하고, 새로 받은 토큰까지 폐기된다.
        refresh(first).andExpect(status().isUnauthorized());
        refresh(second).andExpect(status().isUnauthorized());
    }

    @Test
    void 로그아웃하면_리프레시_토큰을_쓸수없다() throws Exception {
        String refreshToken = read(signupAndLogin(), "$.refreshToken");

        mockMvc.perform(post("/api/v1/auth/logout")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"refreshToken": "%s"}
                                """.formatted(refreshToken)))
                .andExpect(status().isNoContent());

        refresh(refreshToken).andExpect(status().isUnauthorized());
    }

    @Test
    void Electron_출처의_CORS_사전요청을_허용한다() throws Exception {
        mockMvc.perform(options("/api/v1/auth/login")
                        .header(HttpHeaders.ORIGIN, "app://jevra")
                        .header(HttpHeaders.ACCESS_CONTROL_REQUEST_METHOD, "POST")
                        .header(HttpHeaders.ACCESS_CONTROL_REQUEST_HEADERS, "Authorization, Content-Type"))
                .andExpect(status().isOk())
                .andExpect(header().string(HttpHeaders.ACCESS_CONTROL_ALLOW_ORIGIN, "app://jevra"));

        mockMvc.perform(options("/api/v1/auth/login")
                        .header(HttpHeaders.ORIGIN, "https://evil.example.com")
                        .header(HttpHeaders.ACCESS_CONTROL_REQUEST_METHOD, "POST"))
                .andExpect(status().isForbidden());
    }

    @Test
    void 기존_비버전_경로는_동작하지_않는다() throws Exception {
        String accessToken = read(signupAndLogin(), "$.accessToken");

        mockMvc.perform(post("/api/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"email": "pm@sk.com", "password": "password123"}
                                """))
                .andExpect(status().isUnauthorized());

        mockMvc.perform(get("/api/users/me").header(HttpHeaders.AUTHORIZATION, "Bearer " + accessToken))
                .andExpect(status().isNotFound());
    }

    @Test
    void 동시_가입_경합으로_유니크_제약이_충돌해도_트랜잭션_롤백후_409를_반환한다() throws Exception {
        String existingEmail = uniqueEmail();
        String existingEmployeeId = uniqueEmployeeId();
        signup(existingEmail, "password123", "EMPLOYEE", existingEmployeeId)
                .andExpect(status().isCreated());

        // 트랜잭션 안의 사전 조회만 통과시켜 실제 PostgreSQL UNIQUE 제약 충돌(트랜잭션 abort)을 재현한다.
        UserRepository racingRepository = new UserRepository(jdbcClient) {
            @Override
            public Optional<User> findByEmail(String email) {
                if (TransactionSynchronizationManager.isActualTransactionActive()) {
                    return Optional.empty();
                }
                return super.findByEmail(email);
            }

            @Override
            public Optional<User> findByEmployeeId(String employeeId) {
                if (TransactionSynchronizationManager.isActualTransactionActive()) {
                    return Optional.empty();
                }
                return super.findByEmployeeId(employeeId);
            }
        };
        AuthService racingAuthService = new AuthService(
                racingRepository,
                refreshTokenRepository,
                accessTokenIssuer,
                passwordEncoder,
                authProperties,
                dataSource);

        // 1) employeeId 유니크 경합 → 409 "이미 연결된 구성원 ID입니다."
        assertThatThrownBy(() -> racingAuthService.signup(
                new SignupRequest(uniqueEmail(), "password123", "테스터", Role.EMPLOYEE, existingEmployeeId)))
                .isInstanceOf(AuthException.class)
                .satisfies(ex -> {
                    AuthException authEx = (AuthException) ex;
                    assertThat(authEx.getStatus()).isEqualTo(HttpStatus.CONFLICT);
                    assertThat(authEx.getMessage()).isEqualTo("이미 연결된 구성원 ID입니다.");
                });

        // 2) employeeId가 포함된 이메일 유니크 경합 → 롤백 후 조회가 25P02 없이 수행되어 409 "이미 가입된 이메일입니다."
        assertThatThrownBy(() -> racingAuthService.signup(
                new SignupRequest(existingEmail, "password123", "테스터", Role.EMPLOYEE, uniqueEmployeeId())))
                .isInstanceOf(AuthException.class)
                .satisfies(ex -> {
                    AuthException authEx = (AuthException) ex;
                    assertThat(authEx.getStatus()).isEqualTo(HttpStatus.CONFLICT);
                    assertThat(authEx.getMessage()).isEqualTo("이미 가입된 이메일입니다.");
                });
    }

    // ---------- 헬퍼 ----------

    private ResultActions signup(String email, String password, String role) throws Exception {
        return mockMvc.perform(post("/api/v1/auth/signup")
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                        {"email": "%s", "password": "%s", "name": "테스트", "role": "%s"}
                        """.formatted(email, password, role)));
    }

    private ResultActions signup(String email, String password, String role, String employeeId) throws Exception {
        return mockMvc.perform(post("/api/v1/auth/signup")
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                        {"email": "%s", "password": "%s", "name": "테스트", "role": "%s", "employeeId": "%s"}
                        """.formatted(email, password, role, employeeId)));
    }

    private MvcResult signupAndLogin() throws Exception {
        String email = uniqueEmail();
        signup(email, "password123", "PM").andExpect(status().isCreated());
        return login(email, "password123").andExpect(status().isOk()).andReturn();
    }

    private ResultActions login(String email, String password) throws Exception {
        return mockMvc.perform(post("/api/v1/auth/login")
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                        {"email": "%s", "password": "%s"}
                        """.formatted(email, password)));
    }

    private ResultActions refresh(String refreshToken) throws Exception {
        return mockMvc.perform(post("/api/v1/auth/refresh")
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                        {"refreshToken": "%s"}
                        """.formatted(refreshToken)));
    }

    private static <T> T read(MvcResult result, String path) throws Exception {
        return JsonPath.read(result.getResponse().getContentAsString(), path);
    }

    private static String uniqueEmail() {
        return "user-" + UUID.randomUUID() + "@sk.com";
    }

    private static String uniqueEmployeeId() {
        return "V" + UUID.randomUUID().toString().replace("-", "").substring(0, 8);
    }
}
