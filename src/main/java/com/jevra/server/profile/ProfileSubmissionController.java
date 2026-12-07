package com.jevra.server.profile;

import com.jevra.server.profile.dto.EmployeeProfileMarkdownResponse;
import com.jevra.server.profile.dto.LatestMarkdownResponse;
import com.jevra.server.profile.dto.ProfileSubmissionCreateRequest;
import com.jevra.server.profile.dto.ProfileSubmissionCreateResponse;
import com.jevra.server.profile.dto.ProfileSubmissionDetailResponse;
import com.jevra.server.profile.dto.ProfileSubmissionListResponse;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.tags.Tag;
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
@Tag(name = "06. 구성원 경력 제출", description = "구성원 본인의 최신 경력 Markdown 조회, 경력 제출·재제출, 타 구성원 승인 경력 조회")
@RestController
@RequestMapping("/api/v1")
public class ProfileSubmissionController {

    private final ProfileSubmissionService submissionService;

    public ProfileSubmissionController(ProfileSubmissionService submissionService) {
        this.submissionService = submissionService;
    }

    /** API-053: 내 최신 경력 Markdown 조회 (제출 중이면 제출본, 없으면 활성 승인본, 둘 다 없으면 NONE). */
    @Operation(
            summary = "내 최신 경력 Markdown 조회 (API-053)",
            description = "[인증 전체] 진행 중인 제출본이 있으면 제출본을, 없으면 활성 승인본을 반환합니다. 둘 다 없으면 NONE을 반환합니다."
    )
    @GetMapping("/profiles/me/latest-markdown")
    public LatestMarkdownResponse latestMarkdown(@AuthenticationPrincipal Jwt jwt) {
        return submissionService.getMyLatestMarkdown(jwt);
    }

    /** 다른 구성원의 승인 경력 Markdown 조회 (역할별 조회 범위, 범위 밖 403, 없는 구성원 404, #119, JEV-173). */
    @Operation(
            summary = "구성원 승인 경력 Markdown 조회",
            description = "[역할별 조회 범위] 다른 구성원의 활성 승인 경력 Markdown을 조회합니다. 권한 범위 밖이면 403, 없는 구성원이면 404를 반환합니다."
    )
    @GetMapping("/employees/{employeeId}/profile")
    public EmployeeProfileMarkdownResponse employeeProfileMarkdown(
            @Parameter(description = "대상 직원 ID") @PathVariable String employeeId,
            @AuthenticationPrincipal Jwt jwt
    ) {
        return submissionService.getEmployeeProfileMarkdown(jwt, employeeId);
    }

    /** API-054: 경력 제출 및 보완 요청 후 재제출 (201 Created). */
    @Operation(
            summary = "경력 제출 / 재제출 (API-054)",
            description = "[인증 전체] 본인의 경력 Markdown을 팀장 검토 대상으로 제출하거나 보완 요청 후 재제출합니다."
    )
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
    @Operation(
            summary = "내 경력 제출 목록 조회 (API-055)",
            description = "[인증 전체] 본인이 제출한 경력 이력과 팀장 검토·HR 반영 상태를 필터링해 페이지네이션 조회합니다."
    )
    @GetMapping("/profile-submissions/me")
    public ProfileSubmissionListResponse mySubmissions(
            @Parameter(description = "제출 상태 필터") @RequestParam(required = false) ProfileSubmissionStatus status,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size,
            @AuthenticationPrincipal Jwt jwt
    ) {
        return submissionService.listMySubmissions(jwt, status, page, size);
    }

    /** API-056: 내 제출 단건 상세 조회 (본인 외 403, 없음 404). */
    @Operation(
            summary = "내 경력 제출 상세 조회 (API-056)",
            description = "[본인 전용] 본인이 제출한 특정 경력 제출 건의 상세 내용과 보완 사유 등을 조회합니다. 타인 제출 건은 403을 반환합니다."
    )
    @GetMapping("/profile-submissions/{submissionId}")
    public ProfileSubmissionDetailResponse detail(
            @Parameter(description = "경력 제출 ID") @PathVariable String submissionId,
            @AuthenticationPrincipal Jwt jwt
    ) {
        return submissionService.getMySubmissionDetail(jwt, submissionId);
    }
}
