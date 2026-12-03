package com.jevra.server.profile.dto;

import java.math.BigDecimal;

/** API-040: 원문 근거 상세 발췌 조회 응답 DTO (#110, JEV-170). */
public record EvidenceDetailResponse(
        String evidenceId,
        String decisionId,
        String employeeId,
        String entityType,
        String standardId,
        String status,
        String method,
        BigDecimal confidence,
        String rawText,
        String sourceRowId,
        String fileId,
        int line,
        String section,
        String subsection,
        String excerpt
) {
}
