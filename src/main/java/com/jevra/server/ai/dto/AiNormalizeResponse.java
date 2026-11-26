package com.jevra.server.ai.dto;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.jevra.server.profile.ProfileFileStatus;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import tools.jackson.databind.JsonNode;

/**
 * AI → BE 경력 파일 정규화 응답 DTO ({@code POST /api/v1/normalize}, AI-001).
 *
 * <p>{@code standardVersion}은 선택 필드이며, MVP에서 비어 있거나 {@code null}이어도 정상 처리한다.
 * {@code preprocessed}는 전처리 표 및 HR 확정({@code POST /api/v1/normalize/hr-decisions})에
 * 재전달할 원본 {@code mentions}를 유연한 {@link JsonNode}로 보존한다.
 */
public record AiNormalizeResponse(
        @NotBlank @Size(max = 200) String fileId,
        @NotBlank @Size(max = 200) String memberId,
        String standardVersion,
        JsonNode preprocessed,
        @NotNull @Valid AiNormalizedPayload normalized
) {

    public AiNormalizeResponse {
        // Jackson은 "preprocessed": null을 NullNode로 역직렬화할 수 있으므로 Java null로 정규화한다.
        if (preprocessed != null && preprocessed.isNull()) {
            preprocessed = null;
        }
    }

    @JsonIgnore
    public boolean requiresHrReview() {
        return normalized != null && normalized.hasPendingHrReview();
    }

    /**
     * AI 정규화 성공 응답을 바탕으로 파일에 반영할 BE 표준 상태를 결정한다.
     * HTTP 오류·타임아웃에 의한 {@link ProfileFileStatus#FAILED}는 호출 클라이언트에서 결정한다.
     */
    @JsonIgnore
    public ProfileFileStatus resolveFileStatus() {
        return requiresHrReview()
                ? ProfileFileStatus.REVIEW_REQUIRED
                : ProfileFileStatus.COMPLETED;
    }
}
