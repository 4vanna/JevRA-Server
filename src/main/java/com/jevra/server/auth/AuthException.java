package com.jevra.server.auth;

import org.springframework.http.HttpStatus;

/** 인증 처리 중 클라이언트에 그대로 알려줄 오류. ApiExceptionHandler가 ProblemDetail로 바꾼다. */
public class AuthException extends RuntimeException {

    private final HttpStatus status;

    public AuthException(HttpStatus status, String message) {
        super(message);
        this.status = status;
    }

    public HttpStatus getStatus() {
        return status;
    }
}
