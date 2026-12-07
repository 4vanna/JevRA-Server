package com.jevra.server.config;

import static org.hamcrest.Matchers.empty;
import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.not;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jevra.server.TestcontainersConfiguration;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;

/** SWAGGER_ENABLED=true로 켠 경우 API 문서(Swagger UI)가 토큰 없이 열리고 /api/v1/** 만 싣는지 검증한다 (#141, JEV-197). */
@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
@TestPropertySource(properties = {
        "springdoc.api-docs.enabled=true",
        "springdoc.swagger-ui.enabled=true"
})
class ApiDocsTests {

    @Autowired
    MockMvc mockMvc;

    @Test
    void apiDocsOpenWithoutTokenAndListOnlyAppApis() throws Exception {
        mockMvc.perform(get("/v3/api-docs"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.info.title", is("JevRA Server API")))
                .andExpect(jsonPath("$.paths['/api/v1/auth/login'].post.tags[0]", is("01. 인증")))
                .andExpect(jsonPath("$.paths['/api/v1/auth/login'].post.summary", is("로그인 (토큰 발급)")))
                .andExpect(jsonPath("$.paths['/api/v1/auth/login'].post.security", is(empty())))
                .andExpect(jsonPath("$.paths['/api/v1/graph/overview'].get.tags[0]", is("04. 지식그래프 탐색")))
                .andExpect(jsonPath("$.paths['/api/v1/chat'].post.summary", is("AI 챗봇 질의 (API-042)")))
                .andExpect(jsonPath("$.paths['/api/v1/users/me'].get.summary", is("내 계정 정보 조회")))
                .andExpect(jsonPath("$.paths['/api/v1/users/me'].get.parameters").doesNotExist())
                .andExpect(jsonPath("$.paths['/api/v1/admin/users'].get.tags[0]", is("14. HR 사용자 관리")))
                .andExpect(jsonPath("$.tags", is(not(empty()))))
                .andExpect(jsonPath("$.paths['/internal/api/v1/standards/export']").doesNotExist())
                .andExpect(jsonPath("$.paths['/health']").doesNotExist())
                .andExpect(jsonPath("$.components.securitySchemes.bearerAuth.scheme", is("bearer")))
                .andExpect(jsonPath("$.security[0].bearerAuth").exists());
    }

    @Test
    void swaggerUiOpensWithoutToken() throws Exception {
        mockMvc.perform(get("/v3/api-docs/swagger-config"))
                .andExpect(status().isOk());
        mockMvc.perform(get("/swagger-ui/index.html"))
                .andExpect(status().isOk());
        mockMvc.perform(get("/swagger-ui.html"))
                .andExpect(status().is3xxRedirection());
    }

    @Test
    void appApisStillNeedTokenOutsideTheDocs() throws Exception {
        mockMvc.perform(get("/api/v1/users/me"))
                .andExpect(status().isUnauthorized());
    }
}
