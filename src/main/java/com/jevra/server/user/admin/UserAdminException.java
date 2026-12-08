package com.jevra.server.user.admin;

import org.springframework.http.HttpStatus;

/** HR 사용자 관리 API 오류. ApiExceptionHandler가 {@code code}를 담은 ProblemDetail로 바꾼다. */
public class UserAdminException extends RuntimeException {

    private final HttpStatus status;
    private final String code;

    private UserAdminException(HttpStatus status, String code, String message) {
        super(message);
        this.status = status;
        this.code = code;
    }

    public static UserAdminException badRequest(String code, String message) {
        return new UserAdminException(HttpStatus.BAD_REQUEST, code, message);
    }

    public static UserAdminException forbidden(String code, String message) {
        return new UserAdminException(HttpStatus.FORBIDDEN, code, message);
    }

    public static UserAdminException conflict(String code, String message) {
        return new UserAdminException(HttpStatus.CONFLICT, code, message);
    }

    public static UserAdminException userNotFound(long userId) {
        return new UserAdminException(HttpStatus.NOT_FOUND, "USER_NOT_FOUND", "사용자를 찾을 수 없습니다: " + userId);
    }

    public HttpStatus getStatus() {
        return status;
    }

    public String getCode() {
        return code;
    }
}
