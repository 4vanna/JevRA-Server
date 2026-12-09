package com.jevra.server.notification;

import java.util.Optional;

/**
 * Slack Web API(Bot Token) 발송 및 이메일 기반 사용자 조회 추상화 (#167, JEV-240).
 */
public interface SlackMessageClient {

    /** 지정한 채널에 메시지를 보내고 Slack 메시지 타임스탬프({@code ts})를 반환한다. */
    String postChannelMessage(String channelId, SlackMessage message);

    /** 지정한 Slack 사용자에게 DM 채널을 열어 메시지를 보내고 {@code ts}를 반환한다. */
    String postDirectMessage(String slackUserId, SlackMessage message);

    /** 이메일로 Slack 워크스페이스 사용자를 조회한다. 없으면 {@link Optional#empty()}. */
    Optional<SlackUserRef> lookupUserByEmail(String email);

    /**
     * 봇 토큰이 설치된 Slack 워크스페이스 ID({@code auth.test}의 {@code team_id}).
     * 확인할 수 없는 환경(mock 등)이면 {@link Optional#empty()}.
     */
    Optional<String> botTeamId();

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
