package com.jevra.server.review;

import com.jevra.server.profile.DecisionMethod;
import com.jevra.server.profile.DecisionStatus;
import com.jevra.server.profile.ProfileNormalizationQueryService;
import com.jevra.server.profile.ReviewClusterStatus;
import com.jevra.server.profile.dto.HrDecisionListResponse;
import com.jevra.server.review.dto.DecisionDetailResponse;
import com.jevra.server.review.dto.DecisionHistoryResponse;
import com.jevra.server.review.dto.PendingReviewListResponse;
import com.jevra.server.review.dto.ResolveReviewClusterRequest;
import com.jevra.server.review.dto.ResolveReviewClusterResponse;
import com.jevra.server.review.dto.ReviewClusterDetailResponse;
import com.jevra.server.review.dto.ReviewClusterListResponse;
import com.jevra.server.review.dto.ReviewDecisionRequest;
import com.jevra.server.review.dto.ReviewDecisionResponse;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * HR 정규화 묶음 검토·확정 및 개별 판정 검토·이력·전체 목록 조회 API (#65 JEV-135, #83 JEV-160).
 *
 * <p>모든 엔드포인트는 {@code ROLE_HR} 전용이며 비 HR 역할({@code PM}, {@code TEAM_LEAD}, {@code EMPLOYEE})은
 * {@code 403 Forbidden}으로 차단된다.
 */
@RestController
@RequestMapping("/api/v1")
@PreAuthorize("hasRole('HR')")
public class HrReviewController {

    private final HrReviewService reviewService;
    private final ProfileNormalizationQueryService normalizationQueryService;

    public HrReviewController(
            HrReviewService reviewService,
            ProfileNormalizationQueryService normalizationQueryService
    ) {
        this.reviewService = reviewService;
        this.normalizationQueryService = normalizationQueryService;
    }

    /** API-027: 묶음 검토 목록 조회 (유형·상태·검색어 필터 + 상태별 건수 요약 포함). */
    @GetMapping("/review-clusters")
    public ReviewClusterListResponse listClusters(
            @RequestParam(required = false) ReviewClusterStatus status,
            @RequestParam(required = false) String entityType,
            @RequestParam(required = false) String q,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size
    ) {
        return reviewService.listClusters(status, entityType, q, page, size);
    }

    /** API-028: 묶음 검토 상세 조회 (원문 행·후보·확신도·관련 파일 포함). */
    @GetMapping("/review-clusters/{clusterId}")
    public ReviewClusterDetailResponse getClusterDetail(@PathVariable String clusterId) {
        return reviewService.getClusterDetail(clusterId);
    }

    /** 묶음 일괄 처리 (APPROVE / OVERRIDE·CORRECT / NEW_STANDARD·REGISTER_NEW / EXCLUDE). */
    @PostMapping("/review-clusters/{clusterId}/resolve")
    public ResolveReviewClusterResponse resolveCluster(
            @PathVariable String clusterId,
            @RequestBody(required = false) ResolveReviewClusterRequest request,
            @AuthenticationPrincipal Jwt jwt
    ) {
        return reviewService.resolveCluster(clusterId, request, jwt);
    }

    /** 개별 검토 대기 목록 조회 (비묶음 TEAM·PROJECT·CLIENT 포함). */
    @GetMapping("/reviews")
    public PendingReviewListResponse listPendingReviews(
            @RequestParam(required = false) String entityType,
            @RequestParam(required = false) String hrReason,
            @RequestParam(required = false) String employeeId,
            @RequestParam(required = false) String fileId,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size
    ) {
        return reviewService.listPendingReviews(entityType, hrReason, employeeId, fileId, page, size);
    }

    /** API-065: HR 전체 판정 이력 목록 조회 (다조건 필터 + 페이지네이션). */
    @GetMapping("/decisions")
    public HrDecisionListResponse listDecisions(
            @RequestParam(required = false) DecisionStatus status,
            @RequestParam(required = false) String entityType,
            @RequestParam(required = false) DecisionMethod method,
            @RequestParam(required = false) String employeeId,
            @RequestParam(required = false) String q,
            @RequestParam(defaultValue = "true") boolean latestOnly,
            @RequestParam(required = false) String from,
            @RequestParam(required = false) String to,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size
    ) {
        return normalizationQueryService.listAllDecisions(
                status, entityType, method, employeeId, q, latestOnly, from, to, page, size
        );
    }

    /** 개별 판정 상세 조회. */
    @GetMapping("/decisions/{decisionId}")
    public DecisionDetailResponse getDecisionDetail(@PathVariable String decisionId) {
        return reviewService.getDecisionDetail(decisionId);
    }

    /** 개별 판정 검토·정정·신규 표준 등록·대상 밖 제외·철회 및 선택적 공식 프로젝트 관계 승인. */
    @PostMapping("/decisions/{decisionId}/reviews")
    public ReviewDecisionResponse reviewDecision(
            @PathVariable String decisionId,
            @RequestBody(required = false) ReviewDecisionRequest request,
            @AuthenticationPrincipal Jwt jwt
    ) {
        return reviewService.reviewDecision(decisionId, request, jwt);
    }

    /** 판정 변경 이력 조회 (V3-22 연동). */
    @GetMapping("/decisions/{decisionId}/history")
    public DecisionHistoryResponse getDecisionHistory(@PathVariable String decisionId) {
        return reviewService.getDecisionHistory(decisionId);
    }
}
