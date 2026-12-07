package com.jevra.server.profile;

import com.jevra.server.profile.dto.EvidenceDetailResponse;
import com.jevra.server.profile.dto.SourceRowDetailResponse;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 원문 근거 상세 발췌(API-040) 및 원본 파일 특정 행 조회(API-041) API (#110, JEV-170).
 */
@Tag(name = "09. 원문 근거 조회", description = "지식그래프 관계 및 검색 결과의 원문 근거 발췌와 원본 파일 행 전체 셀 조회")
@RestController
@RequestMapping("/api/v1")
public class ProfileEvidenceController {

    private final ProfileEvidenceService evidenceService;

    public ProfileEvidenceController(ProfileEvidenceService evidenceService) {
        this.evidenceService = evidenceService;
    }

    /** API-040: 관계·검색 근거 상세 및 원문 발췌 조회. */
    @Operation(
            summary = "관계·검색 원문 근거 상세 조회 (API-040)",
            description = "[역할별 조회 범위] 그래프 관계나 챗봇 검색 결과의 근거 ID로 출처 파일 정보와 원문 발췌 내용을 조회합니다."
    )
    @GetMapping("/evidence/{evidenceId}")
    public EvidenceDetailResponse getEvidence(
            @AuthenticationPrincipal Jwt jwt,
            @Parameter(description = "근거 ID") @PathVariable String evidenceId
    ) {
        return evidenceService.getEvidence(jwt, evidenceId);
    }

    /** API-041: 원본 파일 특정 행 전체 셀 조회. */
    @Operation(
            summary = "원본 파일 특정 행 전체 셀 조회 (API-041)",
            description = "[역할별 조회 범위] 경력 원본 파일에서 추출된 특정 행의 전체 셀 데이터를 조회합니다."
    )
    @GetMapping("/source-rows/{sourceRowId}")
    public SourceRowDetailResponse getSourceRow(
            @AuthenticationPrincipal Jwt jwt,
            @Parameter(description = "원문 추출 행 ID") @PathVariable String sourceRowId
    ) {
        return evidenceService.getSourceRow(jwt, sourceRowId);
    }
}
