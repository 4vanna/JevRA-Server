package com.jevra.server.standard;

import jakarta.annotation.PreDestroy;
import java.net.http.HttpClient;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

/**
 * AI 서버 표준 목록 갱신 통지 클라이언트 ({@code POST /api/v1/standards/refresh}, AI-005).
 *
 * <p>통지는 HR 요청 스레드가 아니라 별도 스레드 하나에서 보낸다. 표준·별칭 저장은 이미 커밋됐으므로
 * HR 응답이 AI 처리(또는 AI 장애 시 연결·읽기 타임아웃)를 기다리지 않게 하기 위해서다.
 * 스레드가 하나라 통지는 들어온 순서대로 하나씩 나가고, AI는 매번 전체 목록을 다시 받으므로 마지막 상태로 맞춰진다.
 *
 * <p>{@code jevra.standard.ai-refresh.mode=mock}일 때는 실제 HTTP 호출 없이 로그만 남긴다.
 * {@code real} 모드에서 호출이 실패해도 BE 표준·별칭 저장은 롤백하거나 차단하지 않고 경고 로그만 남긴다.
 */
@Component
public class AiStandardsRefreshClient {

    private static final Logger log = LoggerFactory.getLogger(AiStandardsRefreshClient.class);

    private final StandardProperties properties;
    private final RestClient restClient;
    private final ExecutorService executor = Executors.newSingleThreadExecutor(task -> {
        Thread thread = new Thread(task, "ai-standards-refresh");
        thread.setDaemon(true);
        return thread;
    });

    public AiStandardsRefreshClient(
            @Value("${ai.server-url:http://localhost:8000}") String aiServerUrl,
            StandardProperties properties
    ) {
        this.properties = properties;
        StandardProperties.AiRefresh cfg = properties.aiRefresh();
        HttpClient http = HttpClient.newBuilder()
                // AI 서버(uvicorn)가 HTTP/2 h2c 업그레이드 헤더를 지원하지 않으므로 HTTP/1.1을 사용한다.
                .version(HttpClient.Version.HTTP_1_1)
                .connectTimeout(cfg.connectTimeout())
                .build();
        var factory = new JdkClientHttpRequestFactory(http);
        factory.setReadTimeout(cfg.readTimeout());
        this.restClient = RestClient.builder()
                .baseUrl(aiServerUrl)
                .requestFactory(factory)
                .build();
    }

    /**
     * 표준 마스터 또는 별칭이 변경된 직후(트랜잭션 커밋 후) 호출한다. 통지를 예약만 하고 바로 돌아간다.
     */
    public void notifyRefresh(String catalogVersion) {
        try {
            executor.execute(() -> refreshNow(catalogVersion));
        } catch (RejectedExecutionException e) {
            log.warn("AI 표준 갱신(AI-005) 통지 생략 — 서버 종료 중 (catalogVersion={})", catalogVersion);
        }
    }

    /**
     * 실제 갱신 호출. 통지 스레드에서 실행된다.
     *
     * @return 실제 갱신 호출이 2xx로 성공했거나 mock 모드면 {@code true}, 실패 시 {@code false}
     */
    boolean refreshNow(String catalogVersion) {
        if (!properties.aiRefresh().isReal()) {
            log.debug("AI 표준 갱신(AI-005) mock 모드 — 호출 생략 (catalogVersion={})", catalogVersion);
            return true;
        }
        try {
            restClient.post()
                    .uri("/api/v1/standards/refresh")
                    .retrieve()
                    .toBodilessEntity();
            log.info("AI 표준 갱신(AI-005) 통지 완료 (catalogVersion={})", catalogVersion);
            return true;
        } catch (Exception e) {
            log.warn("AI 표준 갱신(AI-005) 통지 실패 — BE 변경은 유지됨 (catalogVersion={}, reason={})",
                    catalogVersion, e.getMessage());
            return false;
        }
    }

    @PreDestroy
    void shutdown() {
        executor.shutdownNow();
    }
}
