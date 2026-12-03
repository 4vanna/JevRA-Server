package com.jevra.server.employee.dto;

import java.time.LocalDate;
import java.util.List;

/** API-036: PM 투입 가능 여부 조회 응답 DTO (#109, JEV-169). */
public record EmployeeAvailabilityResponse(
        LocalDate startDate,
        LocalDate endDate,
        List<Item> items,
        int page,
        int size,
        long totalElements
) {

    public record Item(
            String employeeId,
            String name,
            String currentTeamId,
            String currentTeamName,
            AvailabilityStatus status,
            String statusMessage,
            List<ConflictParticipation> conflictingParticipations
    ) {
    }

    public record ConflictParticipation(
            String participationId,
            String projectId,
            String projectName,
            LocalDate startDate,
            LocalDate endDate,
            String startMonth,
            String endMonth,
            boolean isOngoing,
            AvailabilityStatus impact,
            String message
    ) {
    }
}
