package com.jevra.server.chat;

import org.springframework.http.HttpStatus;

/** 챗봇 오류. 화면이 구분할 수 있게 code를 함께 보낸다. */
public class ChatException extends RuntimeException {
    private final HttpStatus status;
    private final String code;

    private ChatException(HttpStatus status, String code, String message, Throwable cause) {
        super(message, cause);
        this.status = status;
        this.code = code;
    }

    public static ChatException invalidInput() {
        return new ChatException(HttpStatus.BAD_REQUEST, "CLIENT_VALIDATION_ERROR",
                "질문을 2자 이상 500자 이하로 입력해 주세요.", null);
    }

    public static ChatException notFound() {
        return new ChatException(HttpStatus.NOT_FOUND, "CLIENT_RESOURCE_NOT_FOUND",
                "질문에서 찾을 대상을 확인하지 못했습니다.", null);
    }

    public static ChatException aiUnavailable(Throwable cause) {
        return new ChatException(HttpStatus.SERVICE_UNAVAILABLE, "AI_UNAVAILABLE",
                "지금은 답변할 수 없습니다. 잠시 후 다시 시도해 주세요.", cause);
    }

    public static ChatException graphUnavailable(Throwable cause) {
        return new ChatException(HttpStatus.SERVICE_UNAVAILABLE, "GRAPH_UNAVAILABLE",
                "그래프 데이터베이스에 연결할 수 없습니다. 잠시 후 다시 시도해 주세요.", cause);
    }

    public HttpStatus getStatus() {
        return status;
    }

    public String getCode() {
        return code;
    }
}
