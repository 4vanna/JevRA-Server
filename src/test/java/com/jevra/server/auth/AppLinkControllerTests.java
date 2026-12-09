package com.jevra.server.auth;

import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jevra.server.TestcontainersConfiguration;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;

@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
class AppLinkControllerTests {

    @Autowired
    MockMvc mockMvc;

    @Test
    void slackCallbackPassesQueryToAppWithoutToken() throws Exception {
        mockMvc.perform(get("/auth/slack/callback?code=x&state=y"))
                .andExpect(status().isOk())
                .andExpect(content().contentTypeCompatibleWith(MediaType.TEXT_HTML))
                .andExpect(content().string(containsString("href=\"jevra://auth/slack/callback?code=x&amp;state=y\"")))
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(header().string("Referrer-Policy", "no-referrer"))
                .andExpect(header().string("X-Content-Type-Options", "nosniff"))
                .andExpect(header().string("Content-Security-Policy", containsString("script-src 'sha256-")))
                .andExpect(header().string("Content-Security-Policy", not(containsString("unsafe-inline"))));
    }

    @Test
    void slackCallbackEscapesQueryInHtml() throws Exception {
        mockMvc.perform(get("/auth/slack/callback").with(request -> {
                    request.setQueryString("state=\"><script>alert(1)</script>");
                    return request;
                }))
                .andExpect(status().isOk())
                .andExpect(content().string(not(containsString("<script>alert(1)"))))
                .andExpect(content().string(containsString("state=&quot;&gt;&lt;script&gt;")));
    }

    @Test
    void openPassesScreenPathToApp() throws Exception {
        mockMvc.perform(get("/open/hr/review"))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("href=\"jevra://open/hr/review\"")))
                .andExpect(header().string("Cache-Control", "no-store"));
    }

    @Test
    void openRejectsUnsafePath() throws Exception {
        mockMvc.perform(get("/open/javascript:alert(1)")).andExpect(status().isBadRequest());
        mockMvc.perform(get("/open/hr%2Freview")).andExpect(status().isBadRequest());
        mockMvc.perform(get("/open")).andExpect(status().isBadRequest());
    }
}
