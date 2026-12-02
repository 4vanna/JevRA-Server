package com.jevra.server.ai;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * AI 경력 정규화 호출({@code POST /api/v1/normalize}, AI-001) 설정.
 *
 * <p>기본 타임아웃은 MVP 합의 기준(연결 5초, 응답 30초)을 따르며,
 * {@code mode} 플래그({@code real} / {@code mock})로 실서버와 Mock fixture 클라이언트를 전환한다.
 */
@ConfigurationProperties(prefix = "jevra.ai.normalize")
public record AiNormalizeProperties(
        String mode,
        Duration connectTimeout,
        Duration readTimeout,
        Integer maxAutoRetries,
        Duration retryBackoff,
        Integer poolSize,
        Integer queueCapacity,
        String mockScenario,
        Duration mockDelay
) {

    public static final Duration DEFAULT_CONNECT_TIMEOUT = Duration.ofSeconds(5);
    public static final Duration DEFAULT_READ_TIMEOUT = Duration.ofSeconds(30);
    public static final int DEFAULT_MAX_AUTO_RETRIES = 1;
    public static final Duration DEFAULT_RETRY_BACKOFF = Duration.ofSeconds(1);
    public static final int DEFAULT_POOL_SIZE = 4;
    public static final int DEFAULT_QUEUE_CAPACITY = 100;

    public AiNormalizeProperties {
        if (mode == null || mode.isBlank()) {
            mode = "real";
        }
        if (connectTimeout == null || connectTimeout.isNegative() || connectTimeout.isZero()) {
            connectTimeout = DEFAULT_CONNECT_TIMEOUT;
        }
        if (readTimeout == null || readTimeout.isNegative() || readTimeout.isZero()) {
            readTimeout = DEFAULT_READ_TIMEOUT;
        }
        if (maxAutoRetries == null) {
            maxAutoRetries = DEFAULT_MAX_AUTO_RETRIES;
        } else if (maxAutoRetries < 0) {
            maxAutoRetries = 0;
        }
        if (retryBackoff == null || retryBackoff.isNegative()) {
            retryBackoff = DEFAULT_RETRY_BACKOFF;
        }
        if (poolSize == null || poolSize < 1) {
            poolSize = DEFAULT_POOL_SIZE;
        }
        if (queueCapacity == null || queueCapacity < 1) {
            queueCapacity = DEFAULT_QUEUE_CAPACITY;
        }
        if (mockScenario == null || mockScenario.isBlank()) {
            mockScenario = "auto";
        }
        if (mockDelay == null || mockDelay.isNegative()) {
            mockDelay = Duration.ZERO;
        }
    }

    public boolean isReal() {
        return "real".equalsIgnoreCase(mode.trim());
    }
}
