package com.jevra.server.standard.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/**
 * API-013 별칭 수동 추가 요청 (HR 전용).
 *
 * <p>Notion 명세대로 {@code decisionId}(HR 확정 판정)가 필수다. 비교용 키는 서버가 {@code aliasText}로 만든다.
 */
public record CreateAliasRequest(
        @NotBlank @Size(max = 300) String aliasText,
        @Size(max = 300) String contextKey,
        @NotBlank @Size(max = 200) String decisionId
) {
}
