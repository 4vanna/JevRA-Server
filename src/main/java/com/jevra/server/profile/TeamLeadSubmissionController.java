package com.jevra.server.profile;

import com.jevra.server.profile.dto.TeamLeadApproveRequest;
import com.jevra.server.profile.dto.TeamLeadApproveResponse;
import com.jevra.server.profile.dto.TeamLeadRevisionRequest;
import com.jevra.server.profile.dto.TeamLeadRevisionResponse;
import com.jevra.server.profile.dto.TeamLeadSubmissionDetailResponse;
import com.jevra.server.profile.dto.TeamLeadSubmissionListResponse;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/** 팀장(및 대행 HR) 경력 제출 검토·보완 요청·HR 전송 API (API-057~060, #81, JEV-157). */
@Tag(name = "07. 팀장 경력 검토", description = "팀장(및 대행 HR)의 담당 팀원 경력 제출 목록·상세 검토, 보완 요청, HR 전송 승인")
@RestController
@RequestMapping("/api/v1/team-lead/profile-submissions")
@PreAuthorize("hasAnyRole('TEAM_LEAD', 'HR')")
public class TeamLeadSubmissionController {

    private final TeamLeadSubmissionService reviewService;

    public TeamLeadSubmissionController(TeamLeadSubmissionService reviewService) {
        this.reviewService = reviewService;
    }

    /** API-057: 담당 팀원(HR은 전사) 경력 제출 목록 조회. */
    @Operation(
            summary = "담당 팀원 경력 제출 목록 조회 (API-057)",
            description = "[TEAM_LEAD·HR] 담당 팀원(HR은 전사)의 경력 제출 목록을 상태·직원 ID 필터로 조회합니다."
    )
    @GetMapping
    public TeamLeadSubmissionListResponse list(
            @Parameter(description = "제출 상태 필터") @RequestParam(required = false) ProfileSubmissionStatus status,
            @Parameter(description = "직원 ID 필터") @RequestParam(required = false) String employeeId,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size,
            @AuthenticationPrincipal Jwt jwt
    ) {
        return reviewService.listSubmissions(jwt, status, employeeId, page, size);
    }

    /** API-058: 담당 팀원 경력 제출 상세 조회 (제출본 + 비교용 활성 승인본). */
    @Operation(
            summary = "팀원 경력 제출 상세 조회 (API-058)",
            description = "[TEAM_LEAD·HR] 제출된 경력 본문과 비교용 기존 활성 승인본을 함께 조회합니다."
    )
    @GetMapping("/{submissionId}")
    public TeamLeadSubmissionDetailResponse detail(
            @Parameter(description = "경력 제출 ID") @PathVariable String submissionId,
            @AuthenticationPrincipal Jwt jwt
    ) {
        return reviewService.getSubmissionDetail(jwt, submissionId);
    }

    /** API-059: 보완 요청 (SUBMITTED -> REVISION_REQUESTED). */
    @Operation(
            summary = "경력 보완 요청 (API-059)",
            description = "[TEAM_LEAD·HR] 제출 건에 보완 사유를 남겨 상태를 REVISION_REQUESTED로 전환합니다."
    )
    @PostMapping("/{submissionId}/request-revision")
    public TeamLeadRevisionResponse requestRevision(
            @Parameter(description = "경력 제출 ID") @PathVariable String submissionId,
            @RequestBody(required = false) TeamLeadRevisionRequest request,
            @AuthenticationPrincipal Jwt jwt
    ) {
        String reason = request == null ? null : request.reason();
        return reviewService.requestRevision(jwt, submissionId, reason);
    }

    /** API-060: HR 전송 승인 (202 Accepted, S3 저장 + profile_file/processing_job 생성 + 정규화 시작). */
    @Operation(
            summary = "경력 승인 및 HR 전송 (API-060)",
            description = "[TEAM_LEAD·HR] 제출 건을 승인해 S3 저장, profile_file·processing_job 생성 및 AI 정규화를 비동기로 시작합니다 (202 Accepted)."
    )
    @PostMapping("/{submissionId}/approve")
    @ResponseStatus(HttpStatus.ACCEPTED)
    public TeamLeadApproveResponse approve(
            @Parameter(description = "경력 제출 ID") @PathVariable String submissionId,
            @RequestBody(required = false) TeamLeadApproveRequest request,
            @AuthenticationPrincipal Jwt jwt
    ) {
        String levelGrantReason = request == null ? null : request.levelGrantReason();
        return reviewService.approveAndForwardToHr(jwt, submissionId, levelGrantReason);
    }
}
