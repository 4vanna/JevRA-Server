package com.jevra.server.config;

import static org.hamcrest.Matchers.containsString;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jevra.server.TestcontainersConfiguration;
import com.jevra.server.user.Role;
import com.jevra.server.user.User;
import com.jevra.server.user.UserRepository;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;

/** SWAGGER_AUTH_ENABLED=true일 때 기존 활성 JevRA DB 계정 HTTP Basic Auth로 Swagger 경로가 보호되는지 검증한다 (JEV-207). */
@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
@TestPropertySource(properties = {
        "springdoc.api-docs.enabled=true",
        "springdoc.swagger-ui.enabled=true",
        "jevra.swagger.auth-enabled=true",
        "jevra.swagger.allowed-emails=allowed@sk.com,inactive@sk.com"
})
class ApiDocsBasicAuthTests {

    @Autowired
    MockMvc mockMvc;

    @Autowired
    UserRepository userRepository;

    @Autowired
    PasswordEncoder passwordEncoder;

    @Autowired
    JdbcClient jdbcClient;

    @BeforeEach
    void setUp() {
        jdbcClient.sql("DELETE FROM users WHERE email IN ('allowed@sk.com', 'inactive@sk.com', 'other@sk.com')")
                .update();
        userRepository.insert("allowed@sk.com", passwordEncoder.encode("secret-pass"), "허용사용자", Role.HR);
        User inactive = userRepository.insert(
                "inactive@sk.com", passwordEncoder.encode("secret-pass"), "비활성사용자", Role.HR);
        jdbcClient.sql("UPDATE users SET is_active = false WHERE id = ?").param(inactive.id()).update();
        userRepository.insert("other@sk.com", passwordEncoder.encode("secret-pass"), "미허용사용자", Role.EMPLOYEE);
    }

    @Test
    void requiresHttpBasicAuthOnSwaggerPaths() throws Exception {
        mockMvc.perform(get("/swagger-ui.html"))
                .andExpect(status().isUnauthorized())
                .andExpect(header().string(HttpHeaders.WWW_AUTHENTICATE, containsString("Basic")));
        mockMvc.perform(get("/swagger-ui/index.html"))
                .andExpect(status().isUnauthorized());
        mockMvc.perform(get("/v3/api-docs"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void allowsActiveAllowedUserWithCaseInsensitiveEmail() throws Exception {
        String auth = basic("Allowed@SK.com", "secret-pass");
        mockMvc.perform(get("/v3/api-docs").header(HttpHeaders.AUTHORIZATION, auth))
                .andExpect(status().isOk());
        mockMvc.perform(get("/swagger-ui/index.html").header(HttpHeaders.AUTHORIZATION, auth))
                .andExpect(status().isOk());
        mockMvc.perform(get("/swagger-ui.html").header(HttpHeaders.AUTHORIZATION, auth))
                .andExpect(status().is3xxRedirection());
    }

    @Test
    void rejectsWrongPasswordInactiveUserAndNonAllowedEmail() throws Exception {
        mockMvc.perform(get("/v3/api-docs").header(HttpHeaders.AUTHORIZATION, basic("allowed@sk.com", "wrong")))
                .andExpect(status().isUnauthorized());
        mockMvc.perform(get("/v3/api-docs").header(HttpHeaders.AUTHORIZATION, basic("inactive@sk.com", "secret-pass")))
                .andExpect(status().isUnauthorized());
        mockMvc.perform(get("/v3/api-docs").header(HttpHeaders.AUTHORIZATION, basic("other@sk.com", "secret-pass")))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void preemptiveBasicHeaderDoesNotBreakPublicOrJwtEndpoints() throws Exception {
        String auth = basic("allowed@sk.com", "secret-pass");
        mockMvc.perform(get("/health").header(HttpHeaders.AUTHORIZATION, auth))
                .andExpect(status().isOk());
        mockMvc.perform(get("/api/v1/users/me").header(HttpHeaders.AUTHORIZATION, auth))
                .andExpect(status().isUnauthorized());
    }

    private static String basic(String email, String password) {
        String raw = email + ":" + password;
        return "Basic " + Base64.getEncoder().encodeToString(raw.getBytes(StandardCharsets.UTF_8));
    }
}
