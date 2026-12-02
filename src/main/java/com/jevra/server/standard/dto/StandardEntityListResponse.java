package com.jevra.server.standard.dto;

import java.util.List;

/** API-009 표준 엔티티 검색 페이지 응답. */
public record StandardEntityListResponse(
        List<StandardEntityItem> items,
        int page,
        int size,
        long totalElements
) {
}
