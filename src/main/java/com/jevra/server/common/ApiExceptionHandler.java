package com.jevra.server.common;

import com.jevra.server.auth.AuthException;
import com.jevra.server.profile.ProfileFileException;
import com.jevra.server.repository.GraphUnavailableException;
import com.jevra.server.review.ReviewException;
import com.jevra.server.standard.StandardEntityException;
import com.jevra.server.user.admin.UserAdminException;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.multipart.MaxUploadSizeExceededException;
import org.springframework.web.multipart.MultipartException;
import org.springframework.web.multipart.support.MissingServletRequestPartException;

@RestControllerAdvice
public class ApiExceptionHandler {

    @ExceptionHandler(AuthException.class)
    public ProblemDetail handleAuth(AuthException e) {
        return ProblemDetail.forStatusAndDetail(e.getStatus(), e.getMessage());
    }

    @ExceptionHandler(StandardEntityException.class)
    public ProblemDetail handleStandardEntity(StandardEntityException e) {
        return problem(e.getStatus(), e.getCode(), e.getMessage(), e.getProperties());
    }

    @ExceptionHandler(UserAdminException.class)
    public ProblemDetail handleUserAdmin(UserAdminException e) {
        return problem(e.getStatus(), e.getCode(), e.getMessage(), Map.of());
    }

    @ExceptionHandler(ProfileFileException.class)
    public ProblemDetail handleProfileFile(ProfileFileException e) {
        return problem(e.getStatus(), e.getCode(), e.getMessage(), e.getProperties());
    }

    @ExceptionHandler(ReviewException.class)
    public ProblemDetail handleReview(ReviewException e) {
        return problem(e.getStatus(), e.getCode(), e.getMessage(), e.getProperties());
    }

    @ExceptionHandler(MaxUploadSizeExceededException.class)
    public ProblemDetail handleMaxUploadSize(MaxUploadSizeExceededException e) {
        return problem(
                HttpStatus.CONTENT_TOO_LARGE,
                "PAYLOAD_TOO_LARGE",
                "업로드 파일 크기는 최대 1MiB를 초과할 수 없습니다.",
                Map.of()
        );
    }

    @ExceptionHandler(MissingServletRequestPartException.class)
    public ProblemDetail handleMissingPart(MissingServletRequestPartException e) {
        return problem(
                HttpStatus.BAD_REQUEST,
                "CLIENT_VALIDATION_ERROR",
                "필수 업로드 항목이 누락되었습니다: " + e.getRequestPartName(),
                Map.of()
        );
    }

    /** 업로드와 무관한 API에도 걸리므로 누락된 파라미터 이름을 그대로 알려 준다. */
    @ExceptionHandler(MissingServletRequestParameterException.class)
    public ProblemDetail handleMissingParameter(MissingServletRequestParameterException e) {
        return problem(
                HttpStatus.BAD_REQUEST,
                "CLIENT_VALIDATION_ERROR",
                "필수 요청 파라미터가 누락되었습니다: " + e.getParameterName(),
                Map.of()
        );
    }

    @ExceptionHandler(MultipartException.class)
    public ProblemDetail handleMultipartBadRequest(MultipartException e) {
        return problem(
                HttpStatus.BAD_REQUEST,
                "CLIENT_VALIDATION_ERROR",
                "업로드 요청 형식이 올바르지 않습니다. multipart/form-data로 file을 보내 주세요.",
                Map.of()
        );
    }

    @ExceptionHandler(MethodArgumentTypeMismatchException.class)
    public ProblemDetail handleTypeMismatch(MethodArgumentTypeMismatchException e) {
        return problem(
                HttpStatus.BAD_REQUEST,
                "CLIENT_VALIDATION_ERROR",
                "요청 파라미터 값이 올바르지 않습니다: " + e.getName(),
                Map.of()
        );
    }

    @ExceptionHandler(GraphUnavailableException.class)
    public ProblemDetail handleGraphUnavailable(GraphUnavailableException e) {
        return problem(
                HttpStatus.SERVICE_UNAVAILABLE,
                "GRAPH_UNAVAILABLE",
                "그래프 데이터베이스에 연결할 수 없습니다. 잠시 후 다시 시도해 주세요.",
                Map.of()
        );
    }

    @ExceptionHandler(MethodArgumentNotValidException.class)
    public ProblemDetail handleValidation(MethodArgumentNotValidException e) {
        String detail = e.getBindingResult().getFieldErrors().stream()
                .findFirst()
                .map(error -> error.getField() + ": " + error.getDefaultMessage())
                .orElse("요청 값이 올바르지 않습니다.");
        return problem(HttpStatus.BAD_REQUEST, "CLIENT_VALIDATION_ERROR", detail, Map.of());
    }

    @ExceptionHandler(HttpMessageNotReadableException.class)
    public ProblemDetail handleMessageNotReadable(HttpMessageNotReadableException e) {
        Throwable cursor = e.getCause();
        while (cursor != null) {
            if (cursor instanceof ReviewException re) {
                return handleReview(re);
            }
            if (cursor instanceof ProfileFileException pfe) {
                return handleProfileFile(pfe);
            }
            if (cursor instanceof StandardEntityException see) {
                return handleStandardEntity(see);
            }
            cursor = cursor.getCause();
        }
        return problem(
                HttpStatus.BAD_REQUEST,
                "CLIENT_VALIDATION_ERROR",
                "요청 본문 형식이 올바르지 않습니다.",
                Map.of()
        );
    }

    private static ProblemDetail problem(
            HttpStatus status,
            String code,
            String detail,
            Map<String, Object> properties
    ) {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(status, detail);
        if (code != null && !code.isBlank()) {
            problem.setProperty("code", code);
        }
        properties.forEach(problem::setProperty);
        return problem;
    }
}
