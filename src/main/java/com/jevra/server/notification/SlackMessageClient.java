package com.jevra.server.notification;

import java.util.Optional;

/**
 * Slack Web API(Bot Token) 발송 및 이메일 기반 사용자 조회 추상화 (#167, JEV-240).
 */
public interface SlackMessageClient {

    /** 지정한 채널에 메시지를 보내고 Slack 메시지 타임스탬프({@code ts})를 반환한다. */
    String postChannelMessage(String channelId, String text);

    /** 지정한 Slack 사용자에게 DM 채널을 열어 메시지를 보내고 {@code ts}를 반환한다. */
    String postDirectMessage(String slackUserId, String text);

    /** 이메일로 Slack 워크스페이스 사용자를 조회한다. 없으면 {@link Optional#empty()}. */
    Optional<SlackUserRef> lookupUserByEmail(String email);

    record SlackUserRef(String teamId, String userId) {
    }

    class SlackApiException extends RuntimeException {
        public SlackApiException(String message) {
            super(message);
        }

        public SlackApiException(String message, Throwable cause) {
            super(message, cause);
        }
    }
}
