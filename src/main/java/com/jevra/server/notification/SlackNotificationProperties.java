package com.jevra.server.notification;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * {@code jevra.slack.*} Bot 알림 설정 (#167, JEV-240).
 */
@ConfigurationProperties(prefix = "jevra.slack")
public record SlackNotificationProperties(
        String mode,
        String botToken,
        String hrReviewChannelId,
        String frontendBaseUrl,
        String projectEndCron,
        Boolean lookupByEmailEnabled,
        Duration connectTimeout,
        Duration readTimeout,
        Integer poolSize,
        Integer queueCapacity
) {

    private static final String DEFAULT_MODE = "mock";
    private static final String DEFAULT_FRONTEND_BASE_URL = "http://localhost:8080";
    private static final String DEFAULT_CRON = "0 0 9 * * *";
    private static final Duration DEFAULT_CONNECT_TIMEOUT = Duration.ofSeconds(3);
    private static final Duration DEFAULT_READ_TIMEOUT = Duration.ofSeconds(5);
    private static final int DEFAULT_POOL_SIZE = 2;
    private static final int DEFAULT_QUEUE_CAPACITY = 100;

    public SlackNotificationProperties {
        mode = isBlank(mode) ? DEFAULT_MODE : mode.trim();
        botToken = trimToEmpty(botToken);
        hrReviewChannelId = trimToEmpty(hrReviewChannelId);
        frontendBaseUrl = stripTrailingSlashes(isBlank(frontendBaseUrl) ? DEFAULT_FRONTEND_BASE_URL : frontendBaseUrl.trim());
        projectEndCron = isBlank(projectEndCron) ? DEFAULT_CRON : projectEndCron.trim();
        lookupByEmailEnabled = lookupByEmailEnabled == null ? Boolean.TRUE : lookupByEmailEnabled;
        connectTimeout = connectTimeout == null ? DEFAULT_CONNECT_TIMEOUT : connectTimeout;
        readTimeout = readTimeout == null ? DEFAULT_READ_TIMEOUT : readTimeout;
        poolSize = poolSize == null || poolSize < 1 ? DEFAULT_POOL_SIZE : poolSize;
        queueCapacity = queueCapacity == null || queueCapacity < 1 ? DEFAULT_QUEUE_CAPACITY : queueCapacity;
    }

    public boolean isLookupByEmailEnabled() {
        return Boolean.TRUE.equals(lookupByEmailEnabled);
    }

    private static boolean isBlank(String value) {
        return value == null || value.isBlank();
    }

    private static String trimToEmpty(String value) {
        return value == null ? "" : value.trim();
    }

    private static String stripTrailingSlashes(String url) {
        int end = url.length();
        while (end > 0 && url.charAt(end - 1) == '/') {
            end--;
        }
        return url.substring(0, end);
    }
}
