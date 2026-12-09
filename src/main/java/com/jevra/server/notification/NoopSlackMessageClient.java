package com.jevra.server.notification;

import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * {@code jevra.slack.mode=mock} 환경용 No-op Slack 클라이언트 (#167, JEV-240).
 *
 * <p>외부 HTTP 호출 없이 로그만 남기고 더미 {@code ts}를 반환한다.
 */
public class NoopSlackMessageClient implements SlackMessageClient {

    private static final Logger log = LoggerFactory.getLogger(NoopSlackMessageClient.class);

    @Override
    public String postChannelMessage(String channelId, SlackMessage message) {
        log.info("[MOCK] Slack 채널 메시지 (channel={}): {}", channelId, singleLine(message.fallbackText()));
        return "mock-" + System.currentTimeMillis();
    }

    @Override
    public String postDirectMessage(String slackUserId, SlackMessage message) {
        log.info("[MOCK] Slack DM 메시지 (user={}): {}", slackUserId, singleLine(message.fallbackText()));
        return "mock-" + System.currentTimeMillis();
    }

    @Override
    public Optional<SlackUserRef> lookupUserByEmail(String email) {
        log.debug("[MOCK] Slack users.lookupByEmail 생략 (email={})", email);
        return Optional.empty();
    }

    @Override
    public Optional<String> botTeamId() {
        return Optional.empty();
    }

    private static String singleLine(String text) {
        return text == null ? "" : text.replace('\n', ' ');
    }
}
