package com.jevra.server.ai.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/**
 * BE → AI 경력 파일 정규화 요청 DTO ({@code POST /api/v1/normalize}, AI-001).
 */
public record AiNormalizeRequest(
        @NotBlank @Size(max = 200) String fileId,
        @NotBlank @Size(max = 200) String memberId,
        @NotBlank String markdown
) {
}
