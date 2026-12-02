package com.jevra.server.review;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** HR 검토·확정 도메인 설정 ({@link AiHrDecisionClient} Real/Mock 전환). */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(ReviewProperties.class)
public class ReviewConfig {

    @Bean
    AiHrDecisionClient aiHrDecisionClient(
            @Value("${ai.server-url:http://localhost:8000}") String aiServerUrl,
            ReviewProperties properties
    ) {
        if (properties.aiHrDecisions().isReal()) {
            return new HttpAiHrDecisionClient(aiServerUrl, properties.aiHrDecisions());
        }
        return new MockAiHrDecisionClient();
    }
}
