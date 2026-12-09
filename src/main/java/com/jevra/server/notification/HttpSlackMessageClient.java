package com.jevra.server.notification;

import com.fasterxml.jackson.annotation.JsonProperty;
import java.net.http.HttpClient;
import java.time.Duration;
import java.util.Map;
import java.util.Optional;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

/**
 * Slack Web API(Bot Token {@code xoxb-}) 실연동 클라이언트 (#167, JEV-240).
 *
 * <p>Slack API는 논리 오류에도 HTTP 200과 {@code {"ok": false, "error": "..."}}를 반환하므로
 * 모든 응답에서 {@code ok == true}를 검사한다.
 */
public class HttpSlackMessageClient implements SlackMessageClient {

    private static final String SLACK_API_BASE_URL = "https://slack.com/api";
    private static final String ERROR_USERS_NOT_FOUND = "users_not_found";

    private final String botToken;
    private final RestClient restClient;
    private volatile String cachedBotTeamId;

    public HttpSlackMessageClient(String botToken, Duration connectTimeout, Duration readTimeout) {
        this.botToken = botToken == null ? "" : botToken.trim();
        HttpClient http = HttpClient.newBuilder()
                .connectTimeout(connectTimeout)
                .build();
        var factory = new JdkClientHttpRequestFactory(http);
        factory.setReadTimeout(readTimeout);
        this.restClient = RestClient.builder()
                .baseUrl(SLACK_API_BASE_URL)
                .requestFactory(factory)
                .build();
    }

    /** 테스트 전용 생성자. */
    HttpSlackMessageClient(String botToken, RestClient restClient) {
        this.botToken = botToken == null ? "" : botToken.trim();
        this.restClient = restClient;
    }

    @Override
    public String postChannelMessage(String channelId, SlackMessage message) {
        requireBotToken();
        PostMessageResponse response = postJson(
                "/chat.postMessage",
                Map.of("channel", channelId, "text", message.fallbackText(), "blocks", message.blocks()),
                PostMessageResponse.class,
                "chat.postMessage"
        );
        if (response == null || !response.ok()) {
            throw new SlackApiException("Slack chat.postMessage 실패: " + errorOf(response == null ? null : response.error()));
        }
        return response.ts();
    }

    @Override
    public String postDirectMessage(String slackUserId, SlackMessage message) {
        requireBotToken();
        OpenConversationResponse open = postJson(
                "/conversations.open",
                Map.of("users", slackUserId),
                OpenConversationResponse.class,
                "conversations.open"
        );
        if (open == null || !open.ok() || open.channel() == null || isBlank(open.channel().id())) {
            throw new SlackApiException("Slack conversations.open 실패: " + errorOf(open == null ? null : open.error()));
        }
        return postChannelMessage(open.channel().id(), message);
    }

    @Override
    public Optional<SlackUserRef> lookupUserByEmail(String email) {
        requireBotToken();
        LookupByEmailResponse response;
        try {
            response = restClient.get()
                    .uri(uriBuilder -> uriBuilder
                            .path("/users.lookupByEmail")
                            .queryParam("email", email)
                            .build())
                    .header(HttpHeaders.AUTHORIZATION, "Bearer " + botToken)
                    .retrieve()
                    .body(LookupByEmailResponse.class);
        } catch (RestClientException e) {
            throw new SlackApiException("Slack users.lookupByEmail 요청 실패: " + e.getMessage(), e);
        }

        if (response == null) {
            throw new SlackApiException("Slack users.lookupByEmail 실패: empty_response");
        }
        if (!response.ok()) {
            if (ERROR_USERS_NOT_FOUND.equals(response.error())) {
                return Optional.empty();
            }
            throw new SlackApiException("Slack users.lookupByEmail 실패: " + errorOf(response.error()));
        }
        if (response.user() == null || isBlank(response.user().id())) {
            return Optional.empty();
        }
        return Optional.of(new SlackUserRef(
                trimToNull(response.user().teamId()),
                response.user().id().trim()
        ));
    }

    /** {@code auth.test}로 봇 워크스페이스 ID를 조회하고, 성공하면 프로세스 수명 동안 캐시한다. */
    @Override
    public Optional<String> botTeamId() {
        String cached = cachedBotTeamId;
        if (cached != null) {
            return Optional.of(cached);
        }
        requireBotToken();
        AuthTestResponse response = postJson("/auth.test", Map.of(), AuthTestResponse.class, "auth.test");
        if (response == null || !response.ok()) {
            throw new SlackApiException("Slack auth.test 실패: " + errorOf(response == null ? null : response.error()));
        }
        String teamId = trimToNull(response.teamId());
        if (teamId != null) {
            cachedBotTeamId = teamId;
        }
        return Optional.ofNullable(teamId);
    }

    private <T> T postJson(String path, Map<String, Object> body, Class<T> responseType, String apiName) {
        try {
            return restClient.post()
                    .uri(path)
                    .header(HttpHeaders.AUTHORIZATION, "Bearer " + botToken)
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(body)
                    .retrieve()
                    .body(responseType);
        } catch (RestClientException e) {
            throw new SlackApiException("Slack " + apiName + " 요청 실패: " + e.getMessage(), e);
        }
    }

    private void requireBotToken() {
        if (botToken.isEmpty()) {
            throw new SlackApiException("SLACK_BOT_TOKEN이 설정되지 않았습니다.");
        }
    }

    private static String errorOf(String error) {
        return isBlank(error) ? "empty_response" : error;
    }

    private static boolean isBlank(String value) {
        return value == null || value.isBlank();
    }

    private static String trimToNull(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    private record PostMessageResponse(boolean ok, String ts, String error) {
    }

    private record OpenConversationResponse(boolean ok, Channel channel, String error) {
        private record Channel(String id) {
        }
    }

    private record AuthTestResponse(boolean ok, @JsonProperty("team_id") String teamId, String error) {
    }

    private record LookupByEmailResponse(boolean ok, SlackUser user, String error) {
        private record SlackUser(String id, @JsonProperty("team_id") String teamId) {
        }
    }
}
