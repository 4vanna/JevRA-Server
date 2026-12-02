package com.jevra.server.profile;

import com.jevra.server.profile.dto.DecisionListResponse;
import com.jevra.server.profile.dto.ProcessingJobRetryResponse;
import com.jevra.server.profile.dto.ProfileFileDetailResponse;
import com.jevra.server.profile.dto.ProfileFileListResponse;
import com.jevra.server.profile.dto.ProfileFileUploadResponse;
import com.jevra.server.profile.dto.SourceRowListResponse;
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
    @PostMapping(consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @PreAuthorize("hasRole('HR')")
    @ResponseStatus(HttpStatus.ACCEPTED)
    public ProfileFileUploadResponse upload(
            @RequestPart("file") MultipartFile file,
            @RequestParam(value = "employeeId", required = false) String employeeId,
            @AuthenticationPrincipal Jwt jwt
    ) {
        return profileFileService.uploadMarkdown(file, employeeId, jwt);
    }

    /** API-019: 경력 파일 목록 조회 (역할별 범위 적용). */
    @GetMapping
    public ProfileFileListResponse list(
            @RequestParam(required = false) String employeeId,
            @RequestParam(required = false) ProfileFileStatus status,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size,
            @AuthenticationPrincipal Jwt jwt
    ) {
        return profileFileService.listFiles(jwt, employeeId, status, page, size);
    }

    /** API-020: 경력 파일 단건 상태 조회 (폴링, 역할별 범위 적용). */
    @GetMapping("/{fileId}")
    public ProfileFileDetailResponse detail(
            @PathVariable String fileId,
            @AuthenticationPrincipal Jwt jwt
    ) {
        return profileFileService.getFileDetail(jwt, fileId);
    }

    /** API-022: 경력 파일 재처리 요청 (HR 전용, 202 Accepted). */
    @PostMapping("/{fileId}/processing-jobs")
    @PreAuthorize("hasRole('HR')")
    @ResponseStatus(HttpStatus.ACCEPTED)
    public ProcessingJobRetryResponse retryProcessingJob(@PathVariable String fileId) {
        return profileFileService.requestReprocessing(fileId);
    }

    /** API-023: 파일별 원문 추출 행 목록 조회 (역할별 범위 적용). */
    @GetMapping("/{fileId}/rows")
    public SourceRowListResponse rows(
            @PathVariable String fileId,
            @RequestParam(required = false) String section,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "50") int size,
            @AuthenticationPrincipal Jwt jwt
    ) {
        return queryService.listSourceRows(jwt, fileId, section, page, size);
    }

    /** API-024: 파일별 정규화 판정 목록 조회 (역할별 범위 적용, page/size 미지정 시 전체 반환). */
    @GetMapping("/{fileId}/decisions")
    public DecisionListResponse decisions(
            @PathVariable String fileId,
            @RequestParam(required = false) DecisionStatus status,
            @RequestParam(required = false) String entityType,
            @RequestParam(required = false) DecisionMethod method,
            @RequestParam(required = false) String q,
            @RequestParam(defaultValue = "true") boolean latestOnly,
            @RequestParam(required = false) Integer page,
            @RequestParam(required = false) Integer size,
            @AuthenticationPrincipal Jwt jwt
    ) {
        return queryService.listDecisions(jwt, fileId, status, entityType, method, q, latestOnly, page, size);
    }
}
