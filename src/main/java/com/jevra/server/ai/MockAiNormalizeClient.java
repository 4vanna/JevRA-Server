package com.jevra.server.ai;

import com.jevra.server.ai.dto.AiNormalizeRequest;
import com.jevra.server.ai.dto.AiNormalizeResponse;
import com.jevra.server.ai.dto.AiNormalizedMention;
import com.jevra.server.ai.dto.AiNormalizedPayload;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import org.springframework.core.io.ClassPathResource;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * AI 서버 미배포·로컬 검증 환경용 Mock 정규화 클라이언트.
 *
 * <p>클래스패스 fixture JSON을 읽어 요청의 {@code fileId}·{@code memberId}를 채워 반환한다.
 * {@code mockScenario} 설정({@code review_required}, {@code completed}, {@code auto})에 따라
 * HR 검토 대기 건 포함({@code REVIEW_REQUIRED}) 또는 전원 자동 확정({@code COMPLETED}) 응답을 선택한다.
 * {@code auto} 모드에서는 원문에 {@value #COMPLETED_MARKER}가 포함되면 {@code COMPLETED},
 * 그 외에는 {@code REVIEW_REQUIRED} fixture를 반환한다.
 */
public class MockAiNormalizeClient implements AiNormalizeClient {

    public static final String COMPLETED_MARKER = "[MOCK_COMPLETED]";

    private static final String MOCK_FILE_PREFIX = "mock-file:";
    private static final String REVIEW_REQUIRED_FIXTURE = "fixtures/ai/mock-normalize-review-required.json";
    private static final String COMPLETED_FIXTURE = "fixtures/ai/mock-normalize-completed.json";

    private final ObjectMapper objectMapper;
    private final String mockScenario;
    private final Duration mockDelay;
    private final String reviewRequiredTemplate;
    private final String completedTemplate;

    public MockAiNormalizeClient(ObjectMapper objectMapper, AiNormalizeProperties properties) {
        this.objectMapper = objectMapper;
        this.mockScenario = properties.mockScenario().trim();
        this.mockDelay = properties.mockDelay();
        this.reviewRequiredTemplate = loadFixture(REVIEW_REQUIRED_FIXTURE);
        this.completedTemplate = loadFixture(COMPLETED_FIXTURE);
    }

    @Override
    public AiNormalizeResult normalize(AiNormalizeRequest request) {
        if (!mockDelay.isZero() && !mockDelay.isNegative()) {
            try {
                Thread.sleep(mockDelay.toMillis());
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw AiNormalizeException.timeout("Mock 정규화 대기 중 인터럽트가 발생했습니다.", e);
            }
        }

        String template = selectTemplate(request.markdown());
        AiNormalizeResponse raw = objectMapper.readValue(template, AiNormalizeResponse.class);
        JsonNode patchedPreprocessed = patchPreprocessed(raw.preprocessed(), request.fileId(), request.memberId());
        AiNormalizedPayload patchedNormalized = patchNormalized(raw.normalized(), request.fileId());
        AiNormalizeResponse patched = new AiNormalizeResponse(
                request.fileId(),
                request.memberId(),
                raw.standardVersion(),
                patchedPreprocessed,
                patchedNormalized
        );
        byte[] serialized = objectMapper.writeValueAsString(patched).getBytes(StandardCharsets.UTF_8);
        return new AiNormalizeResult(patched, HttpAiNormalizeClient.sha256Hex(serialized));
    }

    private String selectTemplate(String markdown) {
        if ("completed".equalsIgnoreCase(mockScenario)) {
            return completedTemplate;
        }
        if ("review_required".equalsIgnoreCase(mockScenario) || "review-required".equalsIgnoreCase(mockScenario)) {
            return reviewRequiredTemplate;
        }
        if (markdown != null && markdown.contains(COMPLETED_MARKER)) {
            return completedTemplate;
        }
        return reviewRequiredTemplate;
    }

    private static JsonNode patchPreprocessed(JsonNode preprocessed, String fileId, String memberId) {
        if (preprocessed == null || preprocessed.isNull()) {
            return null;
        }
        JsonNode copy = preprocessed.deepCopy();
        if (copy instanceof ObjectNode obj) {
            obj.put("fileId", fileId);
            obj.put("memberId", memberId);
            patchIdFields(obj.get("sourceRows"), fileId, "rowId");
            patchIdFields(obj.get("mentions"), fileId, "rowId", "mentionId");
        }
        return copy;
    }

    private static void patchIdFields(JsonNode arrayNode, String fileId, String... fieldNames) {
        if (arrayNode == null || !arrayNode.isArray()) {
            return;
        }
        for (JsonNode element : arrayNode) {
            if (element instanceof ObjectNode obj) {
                for (String field : fieldNames) {
                    JsonNode value = obj.get(field);
                    if (value != null && value.isString()) {
                        obj.put(field, replaceMockPrefix(value.asString(), fileId));
                    }
                }
            }
        }
    }

    private static AiNormalizedPayload patchNormalized(AiNormalizedPayload normalized, String fileId) {
        if (normalized == null || normalized.mentions() == null) {
            return normalized;
        }
        List<AiNormalizedMention> patchedMentions = normalized.mentions().stream()
                .map(m -> new AiNormalizedMention(
                        replaceMockPrefix(m.mentionId(), fileId),
                        replaceMockPrefix(m.rowId(), fileId),
                        m.type(),
                        m.sourceField(),
                        m.fragmentIndex(),
                        m.raw(),
                        m.status(),
                        m.standardId(),
                        m.standardName(),
                        m.hrReason(),
                        m.suggestions(),
                        m.confidence(),
                        m.by(),
                        m.modelVersion(),
                        m.reason()
                ))
                .toList();
        return new AiNormalizedPayload(normalized.summary(), patchedMentions);
    }

    private static String replaceMockPrefix(String rawId, String fileId) {
        if (rawId != null && rawId.startsWith(MOCK_FILE_PREFIX)) {
            return fileId + ":" + rawId.substring(MOCK_FILE_PREFIX.length());
        }
        return rawId;
    }

    private static String loadFixture(String classpathLocation) {
        ClassPathResource resource = new ClassPathResource(classpathLocation);
        try (InputStream is = resource.getInputStream()) {
            return new String(is.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new IllegalStateException("Mock AI 정규화 fixture를 읽을 수 없습니다: " + classpathLocation, e);
        }
    }
}
