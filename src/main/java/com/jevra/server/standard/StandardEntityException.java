package com.jevra.server.standard;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.http.HttpStatus;

/** 표준 마스터·별칭·내보내기 도메인 예외. {@link com.jevra.server.common.ApiExceptionHandler}가 ProblemDetail로 변환한다. */
public class StandardEntityException extends RuntimeException {

    private final HttpStatus status;
    private final String code;
    private final Map<String, Object> properties;

    public StandardEntityException(HttpStatus status, String code, String message) {
        this(status, code, message, Map.of());
    }

    public StandardEntityException(
            HttpStatus status,
            String code,
            String message,
            Map<String, Object> properties
    ) {
        super(message);
        this.status = status;
        this.code = code;
        this.properties = properties == null || properties.isEmpty()
                ? Map.of()
                : Collections.unmodifiableMap(new LinkedHashMap<>(properties));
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

    public static StandardEntityException badRequest(String code, String message) {
        return new StandardEntityException(HttpStatus.BAD_REQUEST, code, message);
    }

    public static StandardEntityException unauthorized(String code, String message) {
        return new StandardEntityException(HttpStatus.UNAUTHORIZED, code, message);
    }

    public static StandardEntityException forbidden(String code, String message) {
        return new StandardEntityException(HttpStatus.FORBIDDEN, code, message);
    }

    public static StandardEntityException notFound(String code, String message) {
        return new StandardEntityException(HttpStatus.NOT_FOUND, code, message);
    }

    public static StandardEntityException conflict(String code, String message) {
        return new StandardEntityException(HttpStatus.CONFLICT, code, message);
    }

    public static StandardEntityException conflict(String code, String message, Map<String, Object> properties) {
        return new StandardEntityException(HttpStatus.CONFLICT, code, message, properties);
    }

    public static StandardEntityException unprocessableEntity(String code, String message) {
        return new StandardEntityException(HttpStatus.UNPROCESSABLE_CONTENT, code, message);
    }

    public static StandardEntityException serviceUnavailable(String code, String message) {
        return new StandardEntityException(HttpStatus.SERVICE_UNAVAILABLE, code, message);
    }
}
