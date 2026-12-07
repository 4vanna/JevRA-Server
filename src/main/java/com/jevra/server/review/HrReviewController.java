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
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.tags.Tag;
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
@Tag(name = "10. HR 정규화 검토", description = "HR 전용 묶음 검토, 개별 판정 검토·정정·신규 표준 등록·제외·철회 및 변경 이력 조회")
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
    @Operation(
            summary = "묶음 검토 목록 조회 (API-027)",
            description = "[HR 전용] 동일·유사 원문으로 묶인 정규화 검토 클러스터 목록과 상태별 건수 요약을 조회합니다."
    )
    @GetMapping("/review-clusters")
    public ReviewClusterListResponse listClusters(
            @Parameter(description = "묶음 검토 상태 필터") @RequestParam(required = false) ReviewClusterStatus status,
            @Parameter(description = "엔티티 유형 필터") @RequestParam(required = false) String entityType,
            @Parameter(description = "원문·후보 검색어") @RequestParam(required = false) String q,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size
    ) {
        return reviewService.listClusters(status, entityType, q, page, size);
    }

    /** API-028: 묶음 검토 상세 조회 (원문 행·후보·확신도·관련 파일 포함). */
    @Operation(
            summary = "묶음 검토 상세 조회 (API-028)",
            description = "[HR 전용] 특정 묶음 검토 클러스터에 포함된 원문 행, 추천 표준 후보, 확신도, 관련 파일 목록을 조회합니다."
    )
    @GetMapping("/review-clusters/{clusterId}")
    public ReviewClusterDetailResponse getClusterDetail(
            @Parameter(description = "묶음 검토 클러스터 ID") @PathVariable String clusterId
    ) {
        return reviewService.getClusterDetail(clusterId);
    }

    /** 묶음 일괄 처리 (APPROVE / OVERRIDE·CORRECT / NEW_STANDARD·REGISTER_NEW / EXCLUDE). */
    @Operation(
            summary = "묶음 검토 일괄 처리",
            description = "[HR 전용] 클러스터 내 항목들을 승인(APPROVE), 다른 표준으로 정정(OVERRIDE/CORRECT), 신규 표준 등록(NEW_STANDARD/REGISTER_NEW), 대상 제외(EXCLUDE)로 일괄 확정합니다."
    )
    @PostMapping("/review-clusters/{clusterId}/resolve")
    public ResolveReviewClusterResponse resolveCluster(
            @Parameter(description = "묶음 검토 클러스터 ID") @PathVariable String clusterId,
            @RequestBody(required = false) ResolveReviewClusterRequest request,
            @AuthenticationPrincipal Jwt jwt
    ) {
        return reviewService.resolveCluster(clusterId, request, jwt);
    }

    /** 개별 검토 대기 목록 조회 (비묶음 TEAM·PROJECT·CLIENT 포함). */
    @Operation(
            summary = "개별 검토 대기 목록 조회",
            description = "[HR 전용] 묶음 검토 외 개별 검토가 필요한 항목(TEAM·PROJECT·CLIENT 포함)을 사유·직원·파일별로 조회합니다."
    )
    @GetMapping("/reviews")
    public PendingReviewListResponse listPendingReviews(
            @Parameter(description = "엔티티 유형 필터") @RequestParam(required = false) String entityType,
            @Parameter(description = "HR 검토 사유 코드 필터") @RequestParam(required = false) String hrReason,
            @Parameter(description = "직원 ID 필터") @RequestParam(required = false) String employeeId,
            @Parameter(description = "경력 파일 ID 필터") @RequestParam(required = false) String fileId,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size
    ) {
        return reviewService.listPendingReviews(entityType, hrReason, employeeId, fileId, page, size);
    }

    /** API-065: HR 전체 판정 이력 목록 조회 (다조건 필터 + 페이지네이션). */
    @Operation(
            summary = "HR 전체 판정 이력 목록 조회 (API-065)",
            description = "[HR 전용] 전사 경력 파일에서 생성된 전체 정규화 판정을 상태·유형·방식·직원·기간 조건으로 조회합니다."
    )
    @GetMapping("/decisions")
    public HrDecisionListResponse listDecisions(
            @Parameter(description = "판정 상태 필터") @RequestParam(required = false) DecisionStatus status,
            @Parameter(description = "엔티티 유형 필터") @RequestParam(required = false) String entityType,
            @Parameter(description = "판정 방식 필터") @RequestParam(required = false) DecisionMethod method,
            @Parameter(description = "직원 ID 필터") @RequestParam(required = false) String employeeId,
            @Parameter(description = "원문·표준명 검색어") @RequestParam(required = false) String q,
            @Parameter(description = "true면 최신 처리 버전 판정만 조회") @RequestParam(defaultValue = "true") boolean latestOnly,
            @Parameter(description = "조회 시작 일시 (ISO-8601)") @RequestParam(required = false) String from,
            @Parameter(description = "조회 종료 일시 (ISO-8601)") @RequestParam(required = false) String to,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size
    ) {
        return normalizationQueryService.listAllDecisions(
                status, entityType, method, employeeId, q, latestOnly, from, to, page, size
        );
    }

    /** 개별 판정 상세 조회. */
    @Operation(
            summary = "개별 판정 상세 조회",
            description = "[HR 전용] 특정 정규화 판정의 원문, 매칭 후보, 현재 확정 상태 및 관련 파일 정보를 조회합니다."
    )
    @GetMapping("/decisions/{decisionId}")
    public DecisionDetailResponse getDecisionDetail(
            @Parameter(description = "정규화 판정 ID") @PathVariable String decisionId
    ) {
        return reviewService.getDecisionDetail(decisionId);
    }

    /** 개별 판정 검토·정정·신규 표준 등록·대상 밖 제외·철회 및 선택적 공식 프로젝트 관계 승인. */
    @Operation(
            summary = "개별 판정 검토·정정·철회 처리",
            description = "[HR 전용] 개별 정규화 판정을 승인·정정·신규 표준 등록·제외·철회하고, 필요 시 공식 프로젝트 관계 승인까지 함께 처리합니다."
    )
    @PostMapping("/decisions/{decisionId}/reviews")
    public ReviewDecisionResponse reviewDecision(
            @Parameter(description = "정규화 판정 ID") @PathVariable String decisionId,
            @RequestBody(required = false) ReviewDecisionRequest request,
            @AuthenticationPrincipal Jwt jwt
    ) {
        return reviewService.reviewDecision(decisionId, request, jwt);
    }

    /** 판정 변경 이력 조회 (V3-22 연동). */
    @Operation(
            summary = "판정 변경 이력 조회",
            description = "[HR 전용] 특정 정규화 판정에 대한 HR 검토·정정·철회 변경 이력을 시간순으로 조회합니다."
    )
    @GetMapping("/decisions/{decisionId}/history")
    public DecisionHistoryResponse getDecisionHistory(
            @Parameter(description = "정규화 판정 ID") @PathVariable String decisionId
    ) {
        return reviewService.getDecisionHistory(decisionId);
    }
}
