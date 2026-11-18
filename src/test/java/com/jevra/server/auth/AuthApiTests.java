package com.jevra.server.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.BDDMockito.given;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.options;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import com.jevra.server.auth.google.GoogleTokenVerifier;
import com.jevra.server.auth.google.GoogleUser;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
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

    @MockitoBean
    GoogleTokenVerifier googleTokenVerifier;

    @Test
    void 회원가입_후_로그인하고_내정보를_조회한다() throws Exception {
        String email = uniqueEmail();
        signup(email, "password123", "HR")
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.tokenType").value("Bearer"))
                .andExpect(jsonPath("$.user.email").value(email))
                .andExpect(jsonPath("$.user.role").value("HR"));

        MvcResult login = mockMvc.perform(post("/api/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"email": "%s", "password": "password123"}
                                """.formatted(email.toUpperCase())))
                .andExpect(status().isOk())
                .andReturn();
        String accessToken = read(login, "$.accessToken");

        mockMvc.perform(get("/api/users/me").header(HttpHeaders.AUTHORIZATION, "Bearer " + accessToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.email").value(email))
                .andExpect(jsonPath("$.role").value("HR"));
    }

    @Test
    void 팀장으로_가입하면_토큰과_내정보에_팀장_역할이_담긴다() throws Exception {
        MvcResult signup = signup(uniqueEmail(), "password123", "TEAM_LEAD")
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.user.role").value("TEAM_LEAD"))
                .andReturn();
        String accessToken = read(signup, "$.accessToken");

        mockMvc.perform(get("/api/users/me").header(HttpHeaders.AUTHORIZATION, "Bearer " + accessToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.role").value("TEAM_LEAD"));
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
    void 비밀번호가_틀리면_401() throws Exception {
        String email = uniqueEmail();
        signup(email, "password123", "PM").andExpect(status().isCreated());

        mockMvc.perform(post("/api/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"email": "%s", "password": "wrong-password"}
                                """.formatted(email)))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void 입력값이_잘못되면_400() throws Exception {
        signup("not-an-email", "short", "PM").andExpect(status().isBadRequest());
    }

    @Test
    void 토큰_없이_보호된_API를_부르면_401() throws Exception {
        mockMvc.perform(get("/api/users/me")).andExpect(status().isUnauthorized());
        mockMvc.perform(get("/api/users/me").header(HttpHeaders.AUTHORIZATION, "Bearer invalid.token.value"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void 리프레시_토큰은_한번만_쓸수있고_재사용하면_모두_폐기된다() throws Exception {
        MvcResult signup = signup(uniqueEmail(), "password123", "PM").andReturn();
        String first = read(signup, "$.refreshToken");

        MvcResult refreshed = refresh(first).andExpect(status().isOk()).andReturn();
        String second = read(refreshed, "$.refreshToken");

        // 이미 쓴 토큰을 다시 쓰면 실패하고, 새로 받은 토큰까지 폐기된다.
        refresh(first).andExpect(status().isUnauthorized());
        refresh(second).andExpect(status().isUnauthorized());
    }

    @Test
    void 로그아웃하면_리프레시_토큰을_쓸수없다() throws Exception {
        MvcResult signup = signup(uniqueEmail(), "password123", "PM").andReturn();
        String refreshToken = read(signup, "$.refreshToken");

        mockMvc.perform(post("/api/auth/logout")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"refreshToken": "%s"}
                                """.formatted(refreshToken)))
                .andExpect(status().isNoContent());

        refresh(refreshToken).andExpect(status().isUnauthorized());
    }

    @Test
    void 구글_첫_로그인이면_계정을_만들고_다음엔_같은_계정으로_로그인한다() throws Exception {
        String email = uniqueEmail();
        given(googleTokenVerifier.verify(anyString()))
                .willReturn(new GoogleUser("google-" + email, email, "구글 사용자"));

        MvcResult first = googleLogin(null).andExpect(status().isOk())
                .andExpect(jsonPath("$.user.email").value(email))
                .andExpect(jsonPath("$.user.role").value("PM"))
                .andReturn();
        MvcResult second = googleLogin("HR").andExpect(status().isOk()).andReturn();

        // 두 번째 로그인에서 role을 보내도 기존 계정의 역할은 바뀌지 않는다.
        assertThat(read(second, "$.user.id").toString())
                .isEqualTo(read(first, "$.user.id").toString());
        assertThat(read(second, "$.user.role").toString()).isEqualTo("PM");
    }

    @Test
    void 이메일로_가입한_계정에_구글을_연결한다() throws Exception {
        String email = uniqueEmail();
        MvcResult signup = signup(email, "password123", "HR").andReturn();
        given(googleTokenVerifier.verify(anyString()))
                .willReturn(new GoogleUser("google-" + email, email, "구글 사용자"));

        MvcResult google = googleLogin(null).andExpect(status().isOk()).andReturn();

        assertThat(read(google, "$.user.id").toString())
                .isEqualTo(read(signup, "$.user.id").toString());
    }

    @Test
    void 구글_토큰이_유효하지_않으면_401() throws Exception {
        given(googleTokenVerifier.verify(anyString()))
                .willThrow(new AuthException(HttpStatus.UNAUTHORIZED, "invalid"));

        googleLogin(null).andExpect(status().isUnauthorized());
    }

    @Test
    void Electron_출처의_CORS_사전요청을_허용한다() throws Exception {
        mockMvc.perform(options("/api/auth/login")
                        .header(HttpHeaders.ORIGIN, "app://jevra")
                        .header(HttpHeaders.ACCESS_CONTROL_REQUEST_METHOD, "POST")
                        .header(HttpHeaders.ACCESS_CONTROL_REQUEST_HEADERS, "Authorization, Content-Type"))
                .andExpect(status().isOk())
                .andExpect(header().string(HttpHeaders.ACCESS_CONTROL_ALLOW_ORIGIN, "app://jevra"));

        mockMvc.perform(options("/api/auth/login")
                        .header(HttpHeaders.ORIGIN, "https://evil.example.com")
                        .header(HttpHeaders.ACCESS_CONTROL_REQUEST_METHOD, "POST"))
                .andExpect(status().isForbidden());
    }

    private ResultActions signup(String email, String password, String role)
            throws Exception {
        return mockMvc.perform(post("/api/auth/signup")
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                        {"email": "%s", "password": "%s", "name": "테스트", "role": "%s"}
                        """.formatted(email, password, role)));
    }

    private ResultActions refresh(String refreshToken) throws Exception {
        return mockMvc.perform(post("/api/auth/refresh")
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                        {"refreshToken": "%s"}
                        """.formatted(refreshToken)));
    }

    private ResultActions googleLogin(String role) throws Exception {
        String roleJson = role == null ? "" : ", \"role\": \"%s\"".formatted(role);
        return mockMvc.perform(post("/api/auth/google")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"idToken\": \"dummy-id-token\"%s}".formatted(roleJson)));
    }

    private static <T> T read(MvcResult result, String path) throws Exception {
        return JsonPath.read(result.getResponse().getContentAsString(), path);
    }

    private static String uniqueEmail() {
        return "user-" + UUID.randomUUID() + "@example.com";
    }
}
