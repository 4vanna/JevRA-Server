package com.jevra.server.review.dto;

import java.util.Map;

/**
 * HR 검토 중 신규 표준 엔티티 등록({@code NEW_STANDARD} / {@code REGISTER_NEW}) 시 전달하는 입력 본문.
 */
public record NewStandardEntityInput(
        String name,
        Map<String, Object> attributes
) {
}
