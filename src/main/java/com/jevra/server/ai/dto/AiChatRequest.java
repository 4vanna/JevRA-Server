package com.jevra.server.ai.dto;

import com.fasterxml.jackson.annotation.JsonInclude;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;

/**
 * 챗봇 질의 해석 요청.
 *
 * @param pending 직전 되묻기에서 받은 값 그대로
 * @param option  사용자가 고른 보기 그대로
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record AiChatRequest(
        String conversationId,
        LocalDate askedAt,
        String question,
        List<Turn> history,
        Map<String, Object> pending,
        Map<String, Object> option,
        String role
) {
    public AiChatRequest(
            String conversationId,
            LocalDate askedAt,
            String question,
            List<Turn> history,
            Map<String, Object> pending,
            Map<String, Object> option
    ) {
        this(conversationId, askedAt, question, history, pending, option, null);
    }

    /** @param query assistant 턴에서 그때 받은 검색 조건 */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record Turn(String role, String text, Map<String, Object> query) {}
}
