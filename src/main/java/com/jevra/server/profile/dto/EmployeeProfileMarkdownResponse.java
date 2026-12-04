package com.jevra.server.profile.dto;

import java.time.Instant;

/**
 * {@code GET /api/v1/employees/{employeeId}/profile} 응답 DTO (#119, JEV-173).
 * 승인된 경력 파일이 없으면 {@code fileId}·{@code sha256}·{@code markdown}·{@code updatedAt}은 {@code null}이다.
 */
public record EmployeeProfileMarkdownResponse(
        String employeeId,
        String fileId,
        String sha256,
        String markdown,
        Instant updatedAt
) {
}
