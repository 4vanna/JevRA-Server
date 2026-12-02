package com.jevra.server.standard.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.util.Map;

/** API-011 신규 표준 엔티티 등록 요청 (HR 전용). */
public record CreateStandardEntityRequest(
        @NotBlank String type,
        @NotBlank @Size(max = 200) String name,
        Map<String, Object> attributes
) {
}
