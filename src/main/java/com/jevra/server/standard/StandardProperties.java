package com.jevra.server.standard;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * 표준 마스터 초기 Seed 적재, 내부 내보내기(API-049) 인증 토큰, AI 갱신(AI-005) 설정.
 */
@ConfigurationProperties(prefix = "jevra.standard")
public record StandardProperties(
        boolean seedEnabled,
        String seedLocation,
        String exportToken,
        AiRefresh aiRefresh
) {
    public StandardProperties {
        if (seedLocation == null || seedLocation.isBlank()) {
            seedLocation = "classpath:seed/standard.yml";
        }
        if (exportToken == null) {
            exportToken = "";
        }
        if (aiRefresh == null) {
            aiRefresh = new AiRefresh("real", Duration.ofSeconds(3), Duration.ofSeconds(10));
        }
    }

    public record AiRefresh(
            String mode,
            Duration connectTimeout,
            Duration readTimeout
    ) {
        public AiRefresh {
            if (mode == null || mode.isBlank()) {
                mode = "real";
            }
            if (connectTimeout == null) {
                connectTimeout = Duration.ofSeconds(3);
            }
            if (readTimeout == null) {
                readTimeout = Duration.ofSeconds(10);
            }
        }

        public boolean isReal() {
            return "real".equalsIgnoreCase(mode.trim());
        }
    }
}
