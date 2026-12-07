package com.jevra.server.chat;

import com.jevra.server.chat.dto.ChatRequest;
import com.jevra.server.chat.dto.ChatResponse;
import com.jevra.server.service.Viewer;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@Tag(name = "05. AI 챗봇", description = "자연어 기반 인재·프로젝트 탐색 및 멀티턴 챗봇 질의")
@RestController
@RequestMapping("/api/v1/chat")
public class ChatController {
    private final ChatService service;

    public ChatController(ChatService service) {
        this.service = service;
    }

    @Operation(
            summary = "AI 챗봇 질의 (API-042)",
            description = "[인증 전체] 자연어 질문과 이전 대화 이력(history)·후속 선택(pending/selectedOption)을 전달해 역할별 권한 범위 내 인재·프로젝트 답변과 근거·그래프 하이라이트를 받습니다."
    )
    @PostMapping
    public ChatResponse chat(@Valid @RequestBody ChatRequest request, @AuthenticationPrincipal Jwt jwt) {
        String accessToken = jwt == null ? null : jwt.getTokenValue();
        return service.chat(request, Viewer.from(jwt), accessToken);
    }

    @ExceptionHandler
    ProblemDetail handle(ChatException e) {
        return problem(e.getStatus(), e.getCode(), e.getMessage());
    }

    @ExceptionHandler
    ProblemDetail handle(MethodArgumentNotValidException e) {
        String detail = e.getBindingResult().getFieldErrors().stream().findFirst()
                .map(error -> error.getField() + ": " + error.getDefaultMessage())
                .orElse("요청 값이 올바르지 않습니다.");
        return problem(HttpStatus.BAD_REQUEST, "CLIENT_VALIDATION_ERROR", detail);
    }

    @ExceptionHandler
    ProblemDetail handle(HttpMessageNotReadableException e) {
        return problem(HttpStatus.BAD_REQUEST, "CLIENT_VALIDATION_ERROR", "요청 JSON을 읽을 수 없습니다.");
    }

    private static ProblemDetail problem(HttpStatus status, String code, String detail) {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(status, detail);
        problem.setProperty("code", code);
        return problem;
    }
}
