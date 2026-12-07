package com.jevra.server.review;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * HR 검토·확정 기능의 AI-002({@code /api/v1/normalize/hr-decisions}) 연동 및
 * 확정 후 Neo4j 그래프 동기화 훅 설정 (#65, JEV-135).
 */
@ConfigurationProperties(prefix = "jevra.review")
public record ReviewProperties(
        AiHrDecisions aiHrDecisions,
        GraphSync graphSync
) {

    public ReviewProperties {
        if (aiHrDecisions == null) {
            aiHrDecisions = new AiHrDecisions("real", Duration.ofSeconds(3), Duration.ofSeconds(10));
        }
        if (graphSync == null) {
            graphSync = new GraphSync(false);
        }
    }

    public record AiHrDecisions(
            String mode,
            Duration connectTimeout,
            Duration readTimeout
    ) {
        public AiHrDecisions {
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

    public record GraphSync(boolean enabled) {
    }
}
