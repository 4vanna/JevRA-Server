package com.jevra.server.review.dto;

import com.jevra.server.review.HrReviewAction;

/**
 * 개별 판정 검토·정정·신규등록·제외·철회 및 선택적 공식 프로젝트 관계 승인 요청
 * ({@code POST /api/v1/decisions/{decisionId}/reviews}).
 */
public record ReviewDecisionRequest(
        HrReviewAction action,
        String standardId,
        NewStandardEntityInput newEntity,
        String reason,
        Boolean syncAlias,
        Boolean approveOfficialRelation,
        String approvedProjectId,
        String approvedClientKind
) {
    public boolean shouldSyncAlias() {
        return syncAlias == null || syncAlias;
    }

    public boolean shouldApproveOfficialRelation() {
        return Boolean.TRUE.equals(approveOfficialRelation);
    }
}
