package com.jevra.server.notification;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * {@code jevra.slack.mode} 설정에 따라 {@link SlackMessageClient} 구현체(Real / Mock)를 등록한다 (#167, JEV-240).
 */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(SlackNotificationProperties.class)
public class SlackNotificationConfig {

    @Bean
    @ConditionalOnProperty(name = "jevra.slack.mode", havingValue = "real")
    SlackMessageClient httpSlackMessageClient(SlackNotificationProperties properties) {
        return new HttpSlackMessageClient(
                properties.botToken(),
                properties.connectTimeout(),
                properties.readTimeout()
        );
    }

    @Bean
    @ConditionalOnProperty(name = "jevra.slack.mode", havingValue = "mock", matchIfMissing = true)
    SlackMessageClient noopSlackMessageClient() {
        return new NoopSlackMessageClient();
    }
}
