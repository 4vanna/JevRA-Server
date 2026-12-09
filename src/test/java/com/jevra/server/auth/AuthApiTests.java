package com.jevra.server.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.options;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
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
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;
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
    void 일반_구성원_역할로_가입하면_토큰과_내정보에_EMPLOYEE_역할과_자동발급_employeeId가_담긴다() throws Exception {
        String email = uniqueEmail();
        MvcResult signupResult = signup(email, "password123", "EMPLOYEE")
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.role").value("EMPLOYEE"))
                .andReturn();
        String assignedId = read(signupResult, "$.employeeId");
        assertThat(assignedId).matches("^V[0-9]{3,}$");
        assertThat(Long.parseLong(assignedId.substring(1))).isGreaterThanOrEqualTo(201L);

        String displayName = jdbcClient.sql("SELECT display_name FROM employee WHERE id = ?")
                .param(assignedId)
                .query(String.class)
                .single();
        assertThat(displayName).isEqualTo("테스트");

        String accessToken = read(login(email, "password123").andExpect(status().isOk()).andReturn(), "$.accessToken");
        Jwt jwt = jwtDecoder.decode(accessToken);
        assertThat(jwt.getClaimAsString("role")).isEqualTo("EMPLOYEE");
        assertThat(jwt.getClaimAsString("employeeId")).isEqualTo(assignedId);

        mockMvc.perform(get("/api/v1/users/me").header(HttpHeaders.AUTHORIZATION, "Bearer " + accessToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.role").value("EMPLOYEE"))
                .andExpect(jsonPath("$.employeeId").value(assignedId));
    }

    @Test
    void employeeId로_가입하면_응답과_Access_토큰과_내정보에_employeeId가_포함된다() throws Exception {
        String email = uniqueEmail();
        String employeeId = uniqueEmployeeId();

        signup(email, "password123", "EMPLOYEE", " " + employeeId + " ")
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.role").value("EMPLOYEE"))
                .andExpect(jsonPath("$.employeeId").value(employeeId));

        // 명시적 employeeId 가입은 기존 동작을 유지해 employee 행을 임의로 만들지 않는다.
        assertThat(jdbcClient.sql("SELECT COUNT(*) FROM employee WHERE id = ?")
                .param(employeeId).query(Integer.class).single()).isZero();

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
    void employeeId가_비어있으면_서로_다른_미사용_사번이_순차_자동발급된다() throws Exception {
        String first = read(signup(uniqueEmail(), "password123", "PM", "   ")
                .andExpect(status().isCreated())
                .andReturn(), "$.employeeId");
        String second = read(signup(uniqueEmail(), "password123", "HR", "")
                .andExpect(status().isCreated())
                .andReturn(), "$.employeeId");

        assertThat(first).matches("^V[0-9]{3,}$");
        assertThat(second).matches("^V[0-9]{3,}$");
        long firstSeq = Long.parseLong(first.substring(1));
        long secondSeq = Long.parseLong(second.substring(1));
        assertThat(firstSeq).isGreaterThanOrEqualTo(201L);
        assertThat(secondSeq).isEqualTo(firstSeq + 1L);

        // employee 테이블이나 users 테이블(소프트 삭제 포함)에만 존재하는 사번도 건너뛴다.
        String empOnlyId = "V" + (secondSeq + 1L);
        String userOnlyId = "V" + (secondSeq + 2L);
        jdbcClient.sql("INSERT INTO employee (id, display_name) VALUES (?, '명단전용')")
                .param(empOnlyId).update();
        signup(uniqueEmail(), "password123", "EMPLOYEE", userOnlyId)
                .andExpect(status().isCreated());
        jdbcClient.sql("UPDATE users SET is_active = FALSE WHERE employee_id = ?")
                .param(userOnlyId).update();

        // 큰 숫자 사번(17자리 포함)이 직접 가입돼도 자동 발급 번호가 튀거나 막히지 않는다.
        signup(uniqueEmail(), "password123", "EMPLOYEE", "V9999")
                .andExpect(status().isCreated());
        signup(uniqueEmail(), "password123", "EMPLOYEE", "V99999999999999999")
                .andExpect(status().isCreated());

        String third = read(signup(uniqueEmail(), "password123", "EMPLOYEE")
                .andExpect(status().isCreated())
                .andReturn(), "$.employeeId");
        String fourth = read(signup(uniqueEmail(), "password123", "EMPLOYEE")
                .andExpect(status().isCreated())
                .andReturn(), "$.employeeId");
        assertThat(third).isEqualTo("V" + (secondSeq + 3L));
        assertThat(fourth).isEqualTo("V" + (secondSeq + 4L));
    }

    @Test
    void 동시_미지정_회원가입에서도_중복_없이_사번과_employee가_생성된다() throws Exception {
        int threads = 6;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch ready = new CountDownLatch(threads);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<String>> futures = new ArrayList<>();
        try {
            for (int i = 0; i < threads; i++) {
                String email = uniqueEmail();
                futures.add(pool.submit(() -> {
                    ready.countDown();
                    start.await(5, TimeUnit.SECONDS);
                    MvcResult res = signup(email, "password123", "EMPLOYEE")
                            .andExpect(status().isCreated())
                            .andReturn();
                    return read(res, "$.employeeId");
                }));
            }
            assertThat(ready.await(5, TimeUnit.SECONDS)).isTrue();
            start.countDown();

            Set<String> issued = new HashSet<>();
            for (Future<String> f : futures) {
                String id = f.get(15, TimeUnit.SECONDS);
                assertThat(id).matches("^V[0-9]{3,}$");
                issued.add(id);
            }
            assertThat(issued).hasSize(threads);
            Integer empCount = jdbcClient.sql("SELECT COUNT(*) FROM employee WHERE id = ANY(?)")
                    .param(issued.toArray(String[]::new))
                    .query(Integer.class)
                    .single();
            assertThat(empCount).isEqualTo(threads);
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void employeeId_미지정_가입후_HR_팀배정_팀장지정_경력제출이_정상동작한다() throws Exception {
        String teamId = "T" + ThreadLocalRandom.current().nextInt(900_000, 999_999);
        jdbcClient.sql("INSERT INTO team (id, name) VALUES (?, '자동발급테스트팀')")
                .param(teamId).update();
        String jobId = jdbcClient.sql("SELECT id FROM job ORDER BY id LIMIT 1")
                .query(String.class)
                .single();

        // 1) HR, 팀장 후보, 팀원 모두 employeeId 미지정 회원가입
        String hrEmail = uniqueEmail();
        signup(hrEmail, "password123", "HR").andExpect(status().isCreated());
        String hrToken = read(login(hrEmail, "password123").andExpect(status().isOk()).andReturn(), "$.accessToken");

        String leadEmail = uniqueEmail();
        MvcResult leadSignup = mockMvc.perform(post("/api/v1/auth/signup")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"email": "%s", "password": "password123", "name": "김팀장", "role": "EMPLOYEE"}
                                """.formatted(leadEmail)))
                .andExpect(status().isCreated())
                .andReturn();
        long leadUserId = ((Number) read(leadSignup, "$.id")).longValue();
        String leadEmpId = read(leadSignup, "$.employeeId");

        String memberEmail = uniqueEmail();
        MvcResult memberSignup = mockMvc.perform(post("/api/v1/auth/signup")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"email": "%s", "password": "password123", "name": "이팀원", "role": "EMPLOYEE"}
                                """.formatted(memberEmail)))
                .andExpect(status().isCreated())
                .andReturn();
        long memberUserId = ((Number) read(memberSignup, "$.id")).longValue();
        String memberEmpId = read(memberSignup, "$.employeeId");
        assertThat(memberEmpId).isNotEqualTo(leadEmpId);

        // 2) HR이 팀장 지정 및 팀원 팀·직무·직책 지정 (400 USER_EMPLOYEE_NOT_LINKED 없이 성공)
        mockMvc.perform(patch("/api/v1/admin/users/" + leadUserId)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + hrToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"role": "TEAM_LEAD", "teamId": "%s", "jobId": "%s", "position": "팀장"}
                                """.formatted(teamId, jobId)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.role").value("TEAM_LEAD"))
                .andExpect(jsonPath("$.employeeId").value(leadEmpId))
                .andExpect(jsonPath("$.team.id").value(teamId));

        mockMvc.perform(patch("/api/v1/admin/users/" + memberUserId)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + hrToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"teamId": "%s", "jobId": "%s", "position": "매니저"}
                                """.formatted(teamId, jobId)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.employeeId").value(memberEmpId))
                .andExpect(jsonPath("$.team.id").value(teamId))
                .andExpect(jsonPath("$.job.id").value(jobId))
                .andExpect(jsonPath("$.position").value("매니저"));

        // 3) 신규 팀원이 경력 최신 MD 조회·제출 목록 조회·경력 제출 수행
        String memberToken = read(login(memberEmail, "password123").andExpect(status().isOk()).andReturn(), "$.accessToken");
        mockMvc.perform(get("/api/v1/profiles/me/latest-markdown")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + memberToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.source").value("NONE"));
        mockMvc.perform(get("/api/v1/profile-submissions/me")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + memberToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items").isEmpty());
        mockMvc.perform(post("/api/v1/profile-submissions")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + memberToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"markdown": "# JevRA 경력 템플릿\\n\\n신규 가입 팀원 경력"}
                                """))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.employeeId").value(memberEmpId));

        // 4) 승격된 팀장이 담당 팀원의 제출 건을 조회 가능
        String leadToken = read(login(leadEmail, "password123").andExpect(status().isOk()).andReturn(), "$.accessToken");
        mockMvc.perform(get("/api/v1/team-lead/profile-submissions")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + leadToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].employeeId").value(memberEmpId));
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

        // 운영(k8s CORS_ALLOWED_ORIGINS=app://jevra)과 같이 로컬 개발 서버 출처도 거절한다 (#165)
        mockMvc.perform(options("/api/v1/auth/login")
                        .header(HttpHeaders.ORIGIN, "http://localhost:5173")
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
