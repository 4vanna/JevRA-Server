package com.jevra.server.standard.dto;

import java.util.Map;

/**
 * API-049 AI용 표준·별칭 전체 내보내기 응답 ({@code GET /internal/api/v1/standards/export}).
 *
 * <p>{@code standard} 맵의 키와 항목 필드는 ERD 테이블·컬럼명을 그대로 사용하며,
 * {@code JevRA-AI/src/standards.py#from_erd} 계약과 일치한다.
 */
public record StandardsExportResponse(
        String version,
        Map<String, Object> standard
) {
}
