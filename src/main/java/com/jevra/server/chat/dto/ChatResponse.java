package com.jevra.server.chat.dto;

import java.util.List;
import java.util.Map;

/** 챗봇 응답. type으로 나뉜다. 검색 결과(answer)는 #61에서 조회와 함께 추가한다. */
public sealed interface ChatResponse {
    String type();

    /** 되묻기. pending과 고른 보기는 앱이 다음 요청에 그대로 보낸다. */
    record Clarify(
            String type,
            String about,
            String question,
            List<Map<String, Object>> options,
            List<Map<String, Object>> resolved,
            Map<String, Object> pending
    ) implements ChatResponse {}

    /** 검색 없이 끝난 안내. */
    record Notice(String type, String reason, String message) implements ChatResponse {
        public static Notice of(String reason, String message) {
            return new Notice("notice", reason, message);
        }
    }
}
