package com.jevra.server.profile;

import com.jevra.server.profile.dto.EvidenceDetailResponse;
import com.jevra.server.profile.dto.SourceRowDetailResponse;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 원문 근거 상세 발췌(API-040) 및 원본 파일 특정 행 조회(API-041) API (#110, JEV-170).
 */
@RestController
@RequestMapping("/api/v1")
public class ProfileEvidenceController {

    private final ProfileEvidenceService evidenceService;

    public ProfileEvidenceController(ProfileEvidenceService evidenceService) {
        this.evidenceService = evidenceService;
    }

    /** API-040: 관계·검색 근거 상세 및 원문 발췌 조회. */
    @GetMapping("/evidence/{evidenceId}")
    public EvidenceDetailResponse getEvidence(
            @AuthenticationPrincipal Jwt jwt,
            @PathVariable String evidenceId
    ) {
        return evidenceService.getEvidence(jwt, evidenceId);
    }

    /** API-041: 원본 파일 특정 행 전체 셀 조회. */
    @GetMapping("/source-rows/{sourceRowId}")
    public SourceRowDetailResponse getSourceRow(
            @AuthenticationPrincipal Jwt jwt,
            @PathVariable String sourceRowId
    ) {
        return evidenceService.getSourceRow(jwt, sourceRowId);
    }
}
