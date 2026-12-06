package com.jevra.server.config;

import io.swagger.v3.oas.models.Components;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.info.Info;
import io.swagger.v3.oas.models.security.SecurityRequirement;
import io.swagger.v3.oas.models.security.SecurityScheme;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * API 문서(Swagger UI) 기본 정보.
 *
 * <p>로그인 API로 받은 Access 토큰을 Swagger UI의 {@code Authorize}에 넣으면 인증이 필요한 API도 문서에서 호출할 수 있다.
 * 토큰 없이 부를 수 있는 API(회원가입·로그인 등)는 토큰을 넣지 않아도 그대로 동작한다.
 */
@Configuration
public class OpenApiConfig {
    static final String BEARER_AUTH = "bearerAuth";

    @Bean
    public OpenAPI jevraOpenApi() {
        return new OpenAPI()
                .info(new Info()
                        .title("JevRA Server API")
                        .version("v1")
                        .description("JevRA 백엔드 API. 필드별 상세 설명은 Notion \"API 기본 명세\"를 기준으로 한다."))
                .components(new Components().addSecuritySchemes(BEARER_AUTH, new SecurityScheme()
                        .type(SecurityScheme.Type.HTTP)
                        .scheme("bearer")
                        .bearerFormat("JWT")
                        .description("POST /api/v1/auth/login 응답의 accessToken")))
                .addSecurityItem(new SecurityRequirement().addList(BEARER_AUTH));
    }
}
