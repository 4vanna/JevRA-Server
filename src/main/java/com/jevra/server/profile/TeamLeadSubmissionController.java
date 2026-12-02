package com.jevra.server.profile;

import com.jevra.server.profile.dto.TeamLeadApproveRequest;
import com.jevra.server.profile.dto.TeamLeadApproveResponse;
import com.jevra.server.profile.dto.TeamLeadRevisionRequest;
import com.jevra.server.profile.dto.TeamLeadRevisionResponse;
import com.jevra.server.profile.dto.TeamLeadSubmissionDetailResponse;
import com.jevra.server.profile.dto.TeamLeadSubmissionListResponse;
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
@RestController
@RequestMapping("/api/v1/team-lead/profile-submissions")
@PreAuthorize("hasAnyRole('TEAM_LEAD', 'HR')")
public class TeamLeadSubmissionController {

    private final TeamLeadSubmissionService reviewService;

    public TeamLeadSubmissionController(TeamLeadSubmissionService reviewService) {
        this.reviewService = reviewService;
    }

    /** API-057: 담당 팀원(HR은 전사) 경력 제출 목록 조회. */
    @GetMapping
    public TeamLeadSubmissionListResponse list(
            @RequestParam(required = false) ProfileSubmissionStatus status,
            @RequestParam(required = false) String employeeId,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size,
            @AuthenticationPrincipal Jwt jwt
    ) {
        return reviewService.listSubmissions(jwt, status, employeeId, page, size);
    }

    /** API-058: 담당 팀원 경력 제출 상세 조회 (제출본 + 비교용 활성 승인본). */
    @GetMapping("/{submissionId}")
    public TeamLeadSubmissionDetailResponse detail(
            @PathVariable String submissionId,
            @AuthenticationPrincipal Jwt jwt
    ) {
        return reviewService.getSubmissionDetail(jwt, submissionId);
    }

    /** API-059: 보완 요청 (SUBMITTED -> REVISION_REQUESTED). */
    @PostMapping("/{submissionId}/request-revision")
    public TeamLeadRevisionResponse requestRevision(
            @PathVariable String submissionId,
            @RequestBody(required = false) TeamLeadRevisionRequest request,
            @AuthenticationPrincipal Jwt jwt
    ) {
        String reason = request == null ? null : request.reason();
        return reviewService.requestRevision(jwt, submissionId, reason);
    }

    /** API-060: HR 전송 승인 (202 Accepted, S3 저장 + profile_file/processing_job 생성 + 정규화 시작). */
    @PostMapping("/{submissionId}/approve")
    @ResponseStatus(HttpStatus.ACCEPTED)
    public TeamLeadApproveResponse approve(
            @PathVariable String submissionId,
            @RequestBody(required = false) TeamLeadApproveRequest request,
            @AuthenticationPrincipal Jwt jwt
    ) {
        String levelGrantReason = request == null ? null : request.levelGrantReason();
        return reviewService.approveAndForwardToHr(jwt, submissionId, levelGrantReason);
    }
}
