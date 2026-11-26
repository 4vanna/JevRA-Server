package com.jevra.server.auth;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.BDDMockito.then;
import static org.mockito.Mockito.atLeastOnce;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.options;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import java.time.Duration;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.ResultActions;

@SpringBootTest
@AutoConfigureMockMvc
class AuthApiTests {

    @Autowired
    MockMvc mockMvc;

    /** 실제 메일 대신 목을 쓰고, 보낸 코드를 꺼내 인증에 사용한다. */
    @MockitoBean
    VerificationMailSender mailSender;

    // ---------- 이메일 인증 ----------

    @Test
    void 인증코드를_받아_인증하고_가입한_뒤_로그인하면_토큰이_발급된다() throws Exception {
        String email = uniqueEmail();
        sendCode(email).andExpect(status().isNoContent());
        verify(email, sentCode(email)).andExpect(status().isNoContent());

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
    void 허용되지_않은_도메인이면_코드를_보내지_않고_400() throws Exception {
        sendCode("user-" + UUID.randomUUID() + "@gmail.com").andExpect(status().isBadRequest());
        then(mailSender).shouldHaveNoInteractions();
    }

    @Test
    void 이메일_인증_없이_가입하면_403() throws Exception {
        signup(uniqueEmail(), "password123", "PM").andExpect(status().isForbidden());
    }

    @Test
    void 코드만_받고_인증하지_않으면_가입할수없다() throws Exception {
        String email = uniqueEmail();
        sendCode(email).andExpect(status().isNoContent());
        signup(email, "password123", "PM").andExpect(status().isForbidden());
    }

    @Test
    void 인증코드가_틀리면_400이고_5번_틀리면_막힌다() throws Exception {
        String email = uniqueEmail();
        sendCode(email).andExpect(status().isNoContent());
        String wrong = sentCode(email).equals("000000") ? "111111" : "000000";

        for (int i = 0; i < 5; i++) {
            verify(email, wrong).andExpect(status().isBadRequest());
        }
        // 횟수를 넘기면 맞는 코드도 거부된다.
        verify(email, sentCode(email)).andExpect(status().isTooManyRequests());
    }

    @Test
    void 인증코드를_바로_다시_요청하면_429() throws Exception {
        String email = uniqueEmail();
        sendCode(email).andExpect(status().isNoContent());
        sendCode(email).andExpect(status().isTooManyRequests());
    }

    @Test
    void 이미_가입된_이메일로_코드를_요청하면_409() throws Exception {
        String email = uniqueEmail();
        signupVerified(email, "password123", "PM").andExpect(status().isCreated());
        sendCode(email).andExpect(status().isConflict());
    }

    @Test
    void 인증코드_형식이_잘못되면_400() throws Exception {
        String email = uniqueEmail();
        sendCode(email).andExpect(status().isNoContent());
        verify(email, "12ab").andExpect(status().isBadRequest());
    }

    // ---------- 회원가입·로그인 ----------

    @Test
    void 팀장으로_가입하면_토큰과_내정보에_팀장_역할이_담긴다() throws Exception {
        String email = uniqueEmail();
        signupVerified(email, "password123", "TEAM_LEAD")
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.role").value("TEAM_LEAD"));
        String accessToken = read(login(email, "password123").andReturn(), "$.accessToken");

        mockMvc.perform(get("/api/v1/users/me").header(HttpHeaders.AUTHORIZATION, "Bearer " + accessToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.role").value("TEAM_LEAD"));
    }

    @Test
    void 없는_역할로_가입하면_400() throws Exception {
        signupVerified(uniqueEmail(), "password123", "ADMIN").andExpect(status().isBadRequest());
    }

    @Test
    void 가입이_끝나면_같은_인증으로_다시_가입할수없다() throws Exception {
        String email = uniqueEmail();
        signupVerified(email, "password123", "PM").andExpect(status().isCreated());
        signup(email, "password456", "PM").andExpect(status().isConflict());
    }

    @Test
    void 비밀번호가_틀리면_401() throws Exception {
        String email = uniqueEmail();
        signupVerified(email, "password123", "PM").andExpect(status().isCreated());
        login(email, "wrong-password").andExpect(status().isUnauthorized());
    }

    @Test
    void 입력값이_잘못되면_400() throws Exception {
        signup("not-an-email", "short", "PM").andExpect(status().isBadRequest());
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
                                {"email": "pm@example.com", "password": "password123"}
                                """))
                .andExpect(status().isUnauthorized());

        mockMvc.perform(get("/api/users/me").header(HttpHeaders.AUTHORIZATION, "Bearer " + accessToken))
                .andExpect(status().isNotFound());
    }

    // ---------- 헬퍼 ----------

    private ResultActions sendCode(String email) throws Exception {
        return mockMvc.perform(post("/api/v1/auth/email/send-code")
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                        {"email": "%s"}
                        """.formatted(email)));
    }

    private ResultActions verify(String email, String code) throws Exception {
        return mockMvc.perform(post("/api/v1/auth/email/verify")
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                        {"email": "%s", "code": "%s"}
                        """.formatted(email, code)));
    }

    /** 목 메일 발송기에 마지막으로 전달된 인증코드. */
    private String sentCode(String email) {
        ArgumentCaptor<String> code = ArgumentCaptor.forClass(String.class);
        then(mailSender).should(atLeastOnce()).send(eq(email), code.capture(), any(Duration.class));
        return code.getValue();
    }

    private ResultActions signup(String email, String password, String role) throws Exception {
        return mockMvc.perform(post("/api/v1/auth/signup")
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                        {"email": "%s", "password": "%s", "name": "테스트", "role": "%s"}
                        """.formatted(email, password, role)));
    }

    /** 코드 요청 → 인증 → 가입까지 한 번에. */
    private ResultActions signupVerified(String email, String password, String role) throws Exception {
        sendCode(email).andExpect(status().isNoContent());
        verify(email, sentCode(email)).andExpect(status().isNoContent());
        return signup(email, password, role);
    }

    private MvcResult signupAndLogin() throws Exception {
        String email = uniqueEmail();
        signupVerified(email, "password123", "PM").andExpect(status().isCreated());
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
        return "user-" + UUID.randomUUID() + "@example.com";
    }
}
