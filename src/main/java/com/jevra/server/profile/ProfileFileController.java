package com.jevra.server.profile;

import com.jevra.server.profile.dto.DecisionListResponse;
import com.jevra.server.profile.dto.ProcessingJobRetryResponse;
import com.jevra.server.profile.dto.ProfileFileDetailResponse;
import com.jevra.server.profile.dto.ProfileFileListResponse;
import com.jevra.server.profile.dto.ProfileFileUploadResponse;
import com.jevra.server.profile.dto.SourceRowListResponse;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

/** 경력 파일 업로드·상태 조회·재처리 및 원문 행/판정 조회 API (API-017, API-019, API-020, API-022, API-023, API-024). */
@Tag(name = "08. 경력 파일 및 정규화 조회", description = "경력 Markdown 업로드, 처리 상태 폴링, 재처리 요청, 원문 행·정규화 판정 결과 조회")
@RestController
@RequestMapping("/api/v1/profile-files")
public class ProfileFileController {

    private final ProfileFileService profileFileService;
    private final ProfileNormalizationQueryService queryService;

    public ProfileFileController(
            ProfileFileService profileFileService,
            ProfileNormalizationQueryService queryService
    ) {
        this.profileFileService = profileFileService;
        this.queryService = queryService;
    }

    /** API-017: 경력 Markdown(.md) 업로드 (HR 전용, 202 Accepted). */
    @Operation(
            summary = "경력 Markdown 파일 업로드 (API-017)",
            description = "[HR 전용] 구성원 경력 Markdown(.md) 파일을 업로드하고 비동기 AI 정규화 작업을 시작합니다 (202 Accepted)."
    )
    @PostMapping(consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @PreAuthorize("hasRole('HR')")
    @ResponseStatus(HttpStatus.ACCEPTED)
    public ProfileFileUploadResponse upload(
            @Parameter(description = "업로드할 경력 Markdown(.md) 파일") @RequestPart("file") MultipartFile file,
            @Parameter(description = "대상 직원 ID (생략 시 파일 내 메타정보 기준)") @RequestParam(value = "employeeId", required = false) String employeeId,
            @AuthenticationPrincipal Jwt jwt
    ) {
        return profileFileService.uploadMarkdown(file, employeeId, jwt);
    }

    /** API-019: 경력 파일 목록 조회 (역할별 범위 적용). */
    @Operation(
            summary = "경력 파일 목록 조회 (API-019)",
            description = "[역할별 조회 범위] 등록된 경력 파일 목록과 처리 상태를 직원 ID·상태 필터로 조회합니다."
    )
    @GetMapping
    public ProfileFileListResponse list(
            @Parameter(description = "직원 ID 필터") @RequestParam(required = false) String employeeId,
            @Parameter(description = "파일 처리 상태 필터") @RequestParam(required = false) ProfileFileStatus status,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size,
            @AuthenticationPrincipal Jwt jwt
    ) {
        return profileFileService.listFiles(jwt, employeeId, status, page, size);
    }

    /** API-020: 경력 파일 단건 상태 조회 (폴링, 역할별 범위 적용). */
    @Operation(
            summary = "경력 파일 단건 상태 조회 (API-020)",
            description = "[역할별 조회 범위] 업로드·승인된 경력 파일의 정규화 및 반영 진행 상태를 단건 폴링 조회합니다."
    )
    @GetMapping("/{fileId}")
    public ProfileFileDetailResponse detail(
            @Parameter(description = "경력 파일 ID") @PathVariable String fileId,
            @AuthenticationPrincipal Jwt jwt
    ) {
        return profileFileService.getFileDetail(jwt, fileId);
    }

    /** API-022: 경력 파일 재처리 요청 (HR 전용, 202 Accepted). */
    @Operation(
            summary = "경력 파일 재처리 요청 (API-022)",
            description = "[HR 전용] 기존 경력 파일에 대해 AI 파싱·정규화 처리 작업을 다시 시작합니다 (202 Accepted)."
    )
    @PostMapping("/{fileId}/processing-jobs")
    @PreAuthorize("hasRole('HR')")
    @ResponseStatus(HttpStatus.ACCEPTED)
    public ProcessingJobRetryResponse retryProcessingJob(
            @Parameter(description = "경력 파일 ID") @PathVariable String fileId
    ) {
        return profileFileService.requestReprocessing(fileId);
    }

    /** API-023: 파일별 원문 추출 행 목록 조회 (역할별 범위 적용). */
    @Operation(
            summary = "파일별 원문 추출 행 목록 조회 (API-023)",
            description = "[역할별 조회 범위] 경력 Markdown에서 파싱된 원문 행 목록을 섹션별로 조회합니다."
    )
    @GetMapping("/{fileId}/rows")
    public SourceRowListResponse rows(
            @Parameter(description = "경력 파일 ID") @PathVariable String fileId,
            @Parameter(description = "섹션명 필터") @RequestParam(required = false) String section,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "50") int size,
            @AuthenticationPrincipal Jwt jwt
    ) {
        return queryService.listSourceRows(jwt, fileId, section, page, size);
    }

    /** API-024: 파일별 정규화 판정 목록 조회 (역할별 범위 적용, page/size 미지정 시 전체 반환). */
    @Operation(
            summary = "파일별 정규화 판정 목록 조회 (API-024)",
            description = "[역할별 조회 범위] 특정 경력 파일에서 생성된 엔티티 정규화 판정 결과를 조회합니다. page/size 미지정 시 전체 반환합니다."
    )
    @GetMapping("/{fileId}/decisions")
    public DecisionListResponse decisions(
            @Parameter(description = "경력 파일 ID") @PathVariable String fileId,
            @Parameter(description = "판정 상태 필터") @RequestParam(required = false) DecisionStatus status,
            @Parameter(description = "엔티티 유형 필터 (SKILL, PROJECT 등)") @RequestParam(required = false) String entityType,
            @Parameter(description = "판정 방식 필터") @RequestParam(required = false) DecisionMethod method,
            @Parameter(description = "원문·표준명 검색어") @RequestParam(required = false) String q,
            @Parameter(description = "true면 최신 처리 버전의 판정만 조회") @RequestParam(defaultValue = "true") boolean latestOnly,
            @RequestParam(required = false) Integer page,
            @RequestParam(required = false) Integer size,
            @AuthenticationPrincipal Jwt jwt
    ) {
        return queryService.listDecisions(jwt, fileId, status, entityType, method, q, latestOnly, page, size);
    }
}
