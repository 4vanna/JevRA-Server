package com.jevra.server.ai;

import com.jevra.server.ai.dto.AiErrorResponse;
import com.jevra.server.ai.dto.AiFailureDetail;
import com.jevra.server.ai.dto.AiNormalizeRequest;
import com.jevra.server.ai.dto.AiNormalizeResponse;
import com.jevra.server.ai.dto.AiProcessingStage;
import jakarta.validation.ConstraintViolation;
import jakarta.validation.Validator;
import java.net.SocketTimeoutException;
import java.net.http.HttpClient;
import java.net.http.HttpTimeoutException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.HexFormat;
import java.util.Set;
import java.util.concurrent.TimeoutException;
import java.util.stream.Collectors;
import org.springframework.http.MediaType;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.HttpServerErrorException;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.ObjectMapper;

/**
 * 실 AI 서버 경력 정규화 HTTP 클라이언트 ({@code POST /api/v1/normalize}, AI-001).
 *
 * <p>AI 서버(uvicorn)가 HTTP/2 h2c 업그레이드 헤더를 지원하지 않으므로 {@link HttpClient.Version#HTTP_1_1}을 사용한다.
 */
public class HttpAiNormalizeClient implements AiNormalizeClient {

    static final String NORMALIZE_PATH = "/api/v1/normalize";

    private final RestClient restClient;
    private final ObjectMapper objectMapper;
    private final Validator validator;

    public HttpAiNormalizeClient(
            String serverUrl,
            Duration connectTimeout,
            Duration readTimeout,
            ObjectMapper objectMapper,
            Validator validator
    ) {
        HttpClient http = HttpClient.newBuilder()
                // 기본값(HTTP/2)은 업그레이드 헤더를 함께 보내는데 AI 서버(uvicorn)가 지원하지 않는다.
                .version(HttpClient.Version.HTTP_1_1)
                .connectTimeout(connectTimeout)
                .build();
        var factory = new JdkClientHttpRequestFactory(http);
        factory.setReadTimeout(readTimeout);
        this.restClient = RestClient.builder()
                .baseUrl(serverUrl)
                .requestFactory(factory)
                .build();
        this.objectMapper = objectMapper;
        this.validator = validator;
    }

    @Override
    public AiNormalizeResult normalize(AiNormalizeRequest request) {
        String requestJson = objectMapper.writeValueAsString(request);
        String rawResponseBody;
        try {
            rawResponseBody = restClient.post()
                    .uri(NORMALIZE_PATH)
                    .contentType(MediaType.APPLICATION_JSON)
                    .accept(MediaType.APPLICATION_JSON)
                    .body(requestJson)
                    .retrieve()
                    .body(String.class);
        } catch (HttpClientErrorException e) {
            throw translateClientError(e);
        } catch (HttpServerErrorException e) {
            throw translateServerError(e);
        } catch (ResourceAccessException e) {
            throw translateNetworkError(e);
        } catch (RestClientException e) {
            if (isTimeoutCause(e)) {
                throw AiNormalizeException.timeout("AI 정규화 응답 시간이 초과되었습니다.", e);
            }
            throw AiNormalizeException.connectionFailed("AI 정규화 호출 중 통신 오류가 발생했습니다.", e);
        }

        if (rawResponseBody == null || rawResponseBody.isBlank()) {
            throw AiNormalizeException.invalidResponse("AI 정규화 응답 본문이 비어 있습니다.", null);
        }

        AiNormalizeResponse parsed;
        try {
            parsed = objectMapper.readValue(rawResponseBody, AiNormalizeResponse.class);
        } catch (JacksonException e) {
            throw AiNormalizeException.invalidResponse("AI 정규화 응답 JSON을 해석할 수 없습니다.", e);
        }

        Set<ConstraintViolation<AiNormalizeResponse>> violations = validator.validate(parsed);
        if (!violations.isEmpty()) {
            String summary = violations.stream()
                    .map(v -> v.getPropertyPath() + ": " + v.getMessage())
                    .limit(3)
                    .collect(Collectors.joining(", "));
            throw AiNormalizeException.invalidResponse("AI 정규화 응답 형식이 계약과 맞지 않습니다: " + summary, null);
        }

        if (!request.fileId().equals(parsed.fileId())) {
            throw AiNormalizeException.invalidResponse(
                    "AI 정규화 응답의 fileId가 요청과 일치하지 않습니다 (expected="
                            + request.fileId() + ", actual=" + parsed.fileId() + ").",
                    null
            );
        }

        String payloadSha256 = sha256Hex(rawResponseBody.getBytes(StandardCharsets.UTF_8));
        return new AiNormalizeResult(parsed, payloadSha256);
    }

    private AiNormalizeException translateClientError(HttpClientErrorException e) {
        int status = e.getStatusCode().value();
        AiFailureDetail detail = parseFailureDetail(e);
        if (status == 422) {
            AiProcessingStage stage = (detail != null && detail.stage() != null)
                    ? detail.stage()
                    : AiProcessingStage.PARSE;
            String code = (detail != null && !detail.code().isBlank()) ? detail.code() : "PARSE_FAILED";
            String message = (detail != null && !detail.message().isBlank())
                    ? detail.message()
                    : "경력 Markdown 파싱에 실패했습니다.";
            return new AiNormalizeException(stage, code, message, false, false, e);
        }
        AiProcessingStage stage = detail != null ? detail.stage() : null;
        String defaultCode = (status == 400) ? "INVALID_INPUT" : "AI_CLIENT_ERROR_" + status;
        String code = (detail != null && !detail.code().isBlank()) ? detail.code() : defaultCode;
        String message = (detail != null && !detail.message().isBlank())
                ? detail.message()
                : "AI 정규화 요청이 거부되었습니다 (HTTP " + status + ").";
        return new AiNormalizeException(stage, code, message, false, false, e);
    }

    private AiNormalizeException translateServerError(HttpServerErrorException e) {
        int status = e.getStatusCode().value();
        AiFailureDetail detail = parseFailureDetail(e);
        AiProcessingStage stage = detail != null ? detail.stage() : null;
        String code = (detail != null && !detail.code().isBlank()) ? detail.code() : "AI_SERVER_ERROR_" + status;
        String message = (detail != null && !detail.message().isBlank())
                ? detail.message()
                : "AI 서버 오류가 발생했습니다 (HTTP " + status + ").";
        boolean retryable = (detail == null) || detail.isRetryable();
        return new AiNormalizeException(stage, code, message, retryable, retryable, e);
    }

    private AiNormalizeException translateNetworkError(ResourceAccessException e) {
        if (isTimeoutCause(e)) {
            return AiNormalizeException.timeout("AI 정규화 응답 시간이 초과되었습니다.", e);
        }
        return AiNormalizeException.connectionFailed("AI 서버에 연결할 수 없습니다.", e);
    }

    private AiFailureDetail parseFailureDetail(RestClientResponseException e) {
        String body = e.getResponseBodyAsString(StandardCharsets.UTF_8);
        if (body == null || body.isBlank()) {
            return null;
        }
        try {
            AiErrorResponse errorResponse = objectMapper.readValue(body, AiErrorResponse.class);
            return errorResponse != null ? errorResponse.error() : null;
        } catch (JacksonException ignored) {
            return null;
        }
    }

    private static boolean isTimeoutCause(Throwable throwable) {
        Throwable cursor = throwable;
        while (cursor != null) {
            if (cursor instanceof HttpTimeoutException
                    || cursor instanceof SocketTimeoutException
                    || cursor instanceof TimeoutException) {
                return true;
            }
            cursor = cursor.getCause();
        }
        return false;
    }

    static String sha256Hex(byte[] bytes) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(bytes);
            return HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 알고리즘을 사용할 수 없습니다.", e);
        }
    }
}
