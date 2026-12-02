package com.jevra.server.review;

import java.net.http.HttpClient;
import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.MediaType;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.web.client.RestClient;

/**
 * 실제 AI 서버({@code POST /api/v1/normalize/hr-decisions}, AI-002) HTTP 클라이언트.
 *
 * <p>AI 서버(uvicorn)가 HTTP/2 h2c 업그레이드를 지원하지 않으므로 HTTP/1.1을 사용한다.
 */
public class HttpAiHrDecisionClient implements AiHrDecisionClient {

    private static final Logger log = LoggerFactory.getLogger(HttpAiHrDecisionClient.class);

    private final RestClient restClient;

    public HttpAiHrDecisionClient(String aiServerUrl, ReviewProperties.AiHrDecisions cfg) {
        HttpClient http = HttpClient.newBuilder()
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

    @Override
    public AiHrDecisionResponse submitDecisions(List<AiHrDecisionItem> decisions) {
        if (decisions == null || decisions.isEmpty()) {
            return AiHrDecisionResponse.empty();
        }
        try {
            AiHrDecisionResponse response = restClient.post()
                    .uri("/api/v1/normalize/hr-decisions")
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(Map.of("decisions", decisions))
                    .retrieve()
                    .body(AiHrDecisionResponse.class);
            if (response == null) {
                return AiHrDecisionResponse.empty();
            }
            log.info("AI HR 확정 전달(AI-002) 완료 (saved={}, skipped={}, aliases={})",
                    response.saved(), response.skipped().size(), response.aliases().size());
            return response;
        } catch (Exception e) {
            log.warn("AI HR 확정 전달(AI-002) 실패 — BE 확정은 유지됨 (count={}, reason={})",
                    decisions.size(), e.getMessage());
            return AiHrDecisionResponse.empty();
        }
    }
}
