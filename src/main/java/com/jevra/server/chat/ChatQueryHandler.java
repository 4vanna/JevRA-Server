package com.jevra.server.chat;

import com.jevra.server.chat.dto.ChatResponse;
import java.time.LocalDate;
import java.util.Map;
import org.springframework.stereotype.Component;

/**
 * AI가 만든 검색 조건(query)을 실행한다.
 * 조회는 #61(검색 요청 양식을 AI에 맞춤) 다음에 연결한다. 그전에는 준비 중이라고 안내한다.
 */
@Component
public class ChatQueryHandler {

    public ChatResponse handle(String question, LocalDate askedAt, Map<String, Object> query) {
        return ChatResponse.Notice.of("SEARCH_NOT_READY", "질문은 이해했지만 검색 기능을 준비하고 있어요.");
    }
}
