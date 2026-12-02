package com.jevra.server.common;

import com.jevra.server.auth.AuthException;
import com.jevra.server.repository.GraphUnavailableException;
import com.jevra.server.standard.StandardEntityException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

@RestControllerAdvice
public class ApiExceptionHandler {

    @ExceptionHandler(AuthException.class)
    public ProblemDetail handleAuth(AuthException e) {
        return ProblemDetail.forStatusAndDetail(e.getStatus(), e.getMessage());
    }

    @ExceptionHandler(StandardEntityException.class)
    public ProblemDetail handleStandardEntity(StandardEntityException e) {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(e.getStatus(), e.getMessage());
        if (e.getCode() != null && !e.getCode().isBlank()) {
            problem.setProperty("code", e.getCode());
        }
        return problem;
    }

    @ExceptionHandler(GraphUnavailableException.class)
    public ProblemDetail handleGraphUnavailable(GraphUnavailableException e) {
        return ProblemDetail.forStatusAndDetail(HttpStatus.SERVICE_UNAVAILABLE,
                "그래프 데이터베이스에 연결할 수 없습니다. 잠시 후 다시 시도해 주세요.");
    }

    @ExceptionHandler(MethodArgumentNotValidException.class)
    public ProblemDetail handleValidation(MethodArgumentNotValidException e) {
        String detail = e.getBindingResult().getFieldErrors().stream()
                .findFirst()
                .map(error -> error.getField() + ": " + error.getDefaultMessage())
                .orElse("요청 값이 올바르지 않습니다.");
        return ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, detail);
    }
}
