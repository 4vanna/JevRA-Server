package com.jevra.server.profile;

import com.jevra.server.standard.StandardEntityType;
import java.time.Instant;

/**
 * {@code decision_log} 다조건 조회 필터.
 *
 * <p>파일별 판정 목록(API-024)뿐 아니라 후속 HR 전체 판정 이력 조회(API-065, #83)에서도
 * 동일한 리포지토리 쿼리를 재사용할 수 있도록 설계했다.
 */
public record DecisionSearchFilter(
        String fileId,
        String employeeId,
        DecisionStatus status,
        StandardEntityType entityType,
        DecisionMethod method,
        String query,
        boolean latestOnly,
        Instant from,
        Instant to
) {
    public static DecisionSearchFilter forFile(
            String fileId,
            DecisionStatus status,
            StandardEntityType entityType,
            DecisionMethod method,
            String query,
            boolean latestOnly
    ) {
        return new DecisionSearchFilter(
                fileId,
                null,
                status,
                entityType,
                method,
                query,
                latestOnly,
                null,
                null
        );
    }
}
