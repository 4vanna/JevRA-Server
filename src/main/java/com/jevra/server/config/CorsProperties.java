package com.jevra.server.config;

import java.util.List;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * jevra.cors.* 설정.
 *
 * @param allowedOrigins API 호출을 허용할 출처. Electron 앱은 app://jevra, 로컬 개발은 http://localhost:5173.
 *                       환경변수 CORS_ALLOWED_ORIGINS(쉼표 구분)로 바꿀 수 있다.
 */
@ConfigurationProperties(prefix = "jevra.cors")
public record CorsProperties(List<String> allowedOrigins) {

    public CorsProperties {
        allowedOrigins = allowedOrigins == null ? List.of() : List.copyOf(allowedOrigins);
    }
}
