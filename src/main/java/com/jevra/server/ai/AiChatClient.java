package com.jevra.server.ai;

import com.jevra.server.ai.dto.AiChatRequest;
import com.jevra.server.ai.dto.AiRankRequest;
import com.jevra.server.ai.dto.AiRankResponse;
import java.net.http.HttpClient;
import java.time.Duration;
import java.util.Map;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

/** AI 챗봇 호출 (AI-003 질의 해석, 후보 랭킹). 형식은 JevRA-AI docs/chatbot_query.md, docs/chatbot_rank.md */
@Component
public class AiChatClient {
    private static final ParameterizedTypeReference<Map<String, Object>> JSON = new ParameterizedTypeReference<>() {};

    private final RestClient client;

    public AiChatClient(
            @Value("${ai.server-url:http://localhost:8000}") String serverUrl,
            @Value("${ai.chat.connect-timeout:5s}") Duration connectTimeout,
            @Value("${ai.chat.read-timeout:40s}") Duration readTimeout) {
        HttpClient http = HttpClient.newBuilder()
                // 기본값(HTTP/2)은 업그레이드 헤더를 함께 보내는데 AI 서버(uvicorn)가 지원하지 않는다.
                .version(HttpClient.Version.HTTP_1_1)
                .connectTimeout(connectTimeout)
                .build();
        var factory = new JdkClientHttpRequestFactory(http);
        factory.setReadTimeout(readTimeout);
        this.client = RestClient.builder().baseUrl(serverUrl).requestFactory(factory).build();
    }

    /** @return AI 응답 그대로 (type: query | clarify | notice) */
    public Map<String, Object> chat(AiChatRequest request) {
        return chat(request, null);
    }

    /**
     * AI 챗봇 엔드포인트를 호출하며, 요청자의 Access 토큰이 있으면 Authorization Bearer 헤더로 그대로 전달한다.
     *
     * @param bearerToken 요청자의 raw JWT (null/blank면 헤더 생략)
     * @return AI 응답 그대로 (type: query | clarify | notice)
     */
    public Map<String, Object> chat(AiChatRequest request, String bearerToken) {
        try {
            RestClient.RequestBodySpec spec = client.post().uri("/api/v1/chat")
                    .contentType(MediaType.APPLICATION_JSON);
            if (bearerToken != null && !bearerToken.isBlank()) {
                spec = spec.header(HttpHeaders.AUTHORIZATION, "Bearer " + bearerToken);
            }
            Map<String, Object> response = spec.body(request).retrieve().body(JSON);
            if (response == null) {
                throw new AiUnavailableException("AI chat response is empty", null);
            }
            return response;
        } catch (HttpClientErrorException.BadRequest e) {
            return Map.of("type", "notice", "reason", "INVALID_INPUT");
        } catch (RestClientException e) {
            throw new AiUnavailableException("AI chat call failed", e);
        }
    }

    public AiRankResponse rank(AiRankRequest request) {
        try {
            AiRankResponse response = client.post().uri("/api/v1/chat/rank")
                    .contentType(MediaType.APPLICATION_JSON).body(request).retrieve().body(AiRankResponse.class);
            if (response == null || response.ranked() == null) {
                throw new AiUnavailableException("AI rank response is empty", null);
            }
            return response;
        } catch (RestClientException e) {
            throw new AiUnavailableException("AI rank call failed", e);
        }
    }
}
