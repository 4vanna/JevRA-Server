package com.jevra.server.chat.dto;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.util.List;
import java.util.Map;

/**
 * 챗봇 질의 (API-042). 대화는 서버에 저장하지 않으므로 앱이 보관한 history와 pending을 함께 받는다.
 *
 * @param conversationId 앱이 만든 대화 ID (로그용)
 * @param pending        직전 응답이 clarify였으면 그때 받은 값 그대로
 * @param option         되묻기에서 고른 보기 그대로. 직접 입력했으면 없음
 */
public record ChatRequest(
        @NotBlank @Pattern(regexp = "[A-Za-z0-9_-]{1,100}") String conversationId,
        @NotBlank @Size(max = 500) String question,
        @Size(max = 50) List<@NotNull @Valid Turn> history,
        Map<String, Object> pending,
        Map<String, Object> option
) {
    public record Turn(
            @NotNull @Pattern(regexp = "user|assistant") String role,
            @NotNull @Size(max = 2000) String text,
            Map<String, Object> query
    ) {}
}
