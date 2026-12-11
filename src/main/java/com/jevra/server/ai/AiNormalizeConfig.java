package com.jevra.server.ai;

import jakarta.validation.Validator;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;
import tools.jackson.databind.ObjectMapper;

/**
 * {@code jevra.ai.normalize.mode} 설정에 따라 {@link AiNormalizeClient} 구현체(Real / Mock)를 등록한다.
 */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(AiNormalizeProperties.class)
public class AiNormalizeConfig {

    @Bean
    @ConditionalOnProperty(name = "jevra.ai.normalize.mode", havingValue = "real", matchIfMissing = true)
    AiNormalizeClient httpAiNormalizeClient(
            @Value("${ai.server-url:http://localhost:8000}") String aiServerUrl,
            AiNormalizeProperties properties,
            ObjectMapper objectMapper,
            Validator validator
    ) {
        return new HttpAiNormalizeClient(
                aiServerUrl,
                properties.connectTimeout(),
                properties.readTimeout(),
                objectMapper,
                validator
        );
    }

    @Bean
    @ConditionalOnProperty(name = "jevra.ai.normalize.mode", havingValue = "mock")
    AiNormalizeClient mockAiNormalizeClient(
            ObjectMapper objectMapper,
            AiNormalizeProperties properties
    ) {
        return new MockAiNormalizeClient(objectMapper, properties);
    }

    @Bean
    @ConditionalOnProperty(name = "jevra.ai.normalize.mode", havingValue = "replay")
    AiNormalizeClient replayAiNormalizeClient(ObjectMapper objectMapper, Environment environment) {
        if (!environment.matchesProfiles("sample-load")) {
            throw new IllegalStateException("replay는 sample-load 프로필에서만 사용할 수 있습니다.");
        }
        return new ReplayAiNormalizeClient(objectMapper);
    }
}
