package com.jevra.server.review;

import java.util.Map;
import org.springframework.http.HttpStatus;

/** HR 묶음 검토·개별 판정 확정·철회 도메인 예외 (#65, JEV-135). */
public class ReviewException extends RuntimeException {

    private final HttpStatus status;
    private final String code;
    private final Map<String, Object> properties;

    public ReviewException(HttpStatus status, String code, String message, Map<String, Object> properties) {
        super(message);
        this.status = status;
        this.code = code;
        this.properties = properties == null ? Map.of() : Map.copyOf(properties);
    }

    public HttpStatus getStatus() {
        return status;
    }

    public String getCode() {
        return code;
    }

    public Map<String, Object> getProperties() {
        return properties;
    }

    public static ReviewException badRequest(String code, String message) {
        return new ReviewException(HttpStatus.BAD_REQUEST, code, message, Map.of());
    }

    public static ReviewException notFound(String code, String message) {
        return new ReviewException(HttpStatus.NOT_FOUND, code, message, Map.of());
    }

    public static ReviewException conflict(String code, String message, Map<String, Object> properties) {
        return new ReviewException(HttpStatus.CONFLICT, code, message, properties);
    }

    public static ReviewException conflict(String code, String message) {
        return conflict(code, message, Map.of());
    }

    public static ReviewException unprocessableEntity(String code, String message) {
        return new ReviewException(HttpStatus.UNPROCESSABLE_CONTENT, code, message, Map.of());
    }
}
