package com.jevra.server.profile;

import com.jevra.server.profile.dto.EmployeeProfileMarkdownResponse;
import com.jevra.server.profile.dto.LatestMarkdownResponse;
import com.jevra.server.profile.dto.ProfileSubmissionCreateRequest;
import com.jevra.server.profile.dto.ProfileSubmissionCreateResponse;
import com.jevra.server.profile.dto.ProfileSubmissionDetailResponse;
import com.jevra.server.profile.dto.ProfileSubmissionListResponse;
import org.springframework.http.HttpStatus;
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

/** 구성원 최신 경력 MD 조회 및 제출·재제출·내 제출 조회 API (API-053~056, #80, JEV-156). */
@RestController
@RequestMapping("/api/v1")
public class ProfileSubmissionController {

    private final ProfileSubmissionService submissionService;

    public ProfileSubmissionController(ProfileSubmissionService submissionService) {
        this.submissionService = submissionService;
    }

    /** API-053: 내 최신 경력 Markdown 조회 (제출 중이면 제출본, 없으면 활성 승인본, 둘 다 없으면 NONE). */
    @GetMapping("/profiles/me/latest-markdown")
    public LatestMarkdownResponse latestMarkdown(@AuthenticationPrincipal Jwt jwt) {
        return submissionService.getMyLatestMarkdown(jwt);
    }

    /** 다른 구성원의 승인 경력 Markdown 조회 (역할별 조회 범위, 범위 밖 403, 없는 구성원 404, #119, JEV-173). */
    @GetMapping("/employees/{employeeId}/profile")
    public EmployeeProfileMarkdownResponse employeeProfileMarkdown(
            @PathVariable String employeeId,
            @AuthenticationPrincipal Jwt jwt
    ) {
        return submissionService.getEmployeeProfileMarkdown(jwt, employeeId);
    }

    /** API-054: 경력 제출 및 보완 요청 후 재제출 (201 Created). */
    @PostMapping("/profile-submissions")
    @ResponseStatus(HttpStatus.CREATED)
    public ProfileSubmissionCreateResponse submit(
            @RequestBody(required = false) ProfileSubmissionCreateRequest request,
            @AuthenticationPrincipal Jwt jwt
    ) {
        String markdown = request == null ? null : request.markdown();
        return submissionService.submitMarkdown(jwt, markdown);
    }

    /** API-055: 내 제출 목록 조회 (상태 필터, 반영 상태 매핑, 페이지네이션). */
    @GetMapping("/profile-submissions/me")
    public ProfileSubmissionListResponse mySubmissions(
            @RequestParam(required = false) ProfileSubmissionStatus status,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size,
            @AuthenticationPrincipal Jwt jwt
    ) {
        return submissionService.listMySubmissions(jwt, status, page, size);
    }

    /** API-056: 내 제출 단건 상세 조회 (본인 외 403, 없음 404). */
    @GetMapping("/profile-submissions/{submissionId}")
    public ProfileSubmissionDetailResponse detail(
            @PathVariable String submissionId,
            @AuthenticationPrincipal Jwt jwt
    ) {
        return submissionService.getMySubmissionDetail(jwt, submissionId);
    }
}
