package com.jevra.server.notification;

import java.util.List;
import java.util.Map;

/**
 * Slack 발송 메시지 (#167, JEV-240).
 *
 * <p>본문(제목 + 항목)과 JevRA 화면으로 이동하는 버튼 1개로 구성한다.
 * {@link #fallbackText()}는 푸시 알림 미리보기와 Block Kit을 표시하지 못하는 환경에서 쓰는 대체 문구이며,
 * {@link #blocks()}는 Slack 클라이언트에 보이는 Block Kit 레이아웃이다.
 *
 * @param title       굵게 표시할 제목
 * @param lines       {@code "라벨: 값"} 형태의 본문 항목
 * @param buttonLabel 버튼 문구 (예: "JevRA에서 검토하기")
 * @param buttonUrl   버튼을 눌렀을 때 열 JevRA 화면 주소
 */
public record SlackMessage(String title, List<String> lines, String buttonLabel, String buttonUrl) {

    static final String OPEN_ACTION_ID = "open_jevra";

    public SlackMessage {
        lines = lines == null ? List.of() : List.copyOf(lines);
    }

    /** 알림 미리보기·대체 문구. 버튼 대신 주소를 마지막 줄에 넣는다. */
    public String fallbackText() {
        StringBuilder sb = new StringBuilder(title);
        for (String line : lines) {
            sb.append("\n- ").append(line);
        }
        sb.append("\n- ").append(buttonLabel).append(": ").append(buttonUrl);
        return sb.toString();
    }

    /** 본문 section + 링크 버튼 actions로 구성한 Block Kit. */
    public List<Map<String, Object>> blocks() {
        StringBuilder body = new StringBuilder("*").append(escape(title)).append("*");
        for (String line : lines) {
            body.append("\n• ").append(escape(line));
        }
        Map<String, Object> section = Map.of(
                "type", "section",
                "text", Map.of("type", "mrkdwn", "text", body.toString())
        );
        Map<String, Object> button = Map.of(
                "type", "button",
                "text", Map.of("type", "plain_text", "text", buttonLabel, "emoji", true),
                "url", buttonUrl,
                "style", "primary",
                "action_id", OPEN_ACTION_ID
        );
        Map<String, Object> actions = Map.of(
                "type", "actions",
                "elements", List.of(button)
        );
        return List.of(section, actions);
    }

    /** Slack mrkdwn 제어 문자(&, <, >)를 이스케이프한다. */
    private static String escape(String value) {
        if (value == null) {
            return "";
        }
        return value.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
    }
}
