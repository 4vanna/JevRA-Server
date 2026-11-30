package com.jevra.server.ai;

/** AI 서버에 연결할 수 없거나 응답을 읽을 수 없을 때. */
public class AiUnavailableException extends RuntimeException {
    public AiUnavailableException(String message, Throwable cause) {
        super(message, cause);
    }
}
