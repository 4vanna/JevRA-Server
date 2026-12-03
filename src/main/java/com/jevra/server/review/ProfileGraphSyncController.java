package com.jevra.server.review;

import com.jevra.server.review.dto.GraphSyncRetryResponse;
import com.jevra.server.review.dto.GraphSyncStatusResponse;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/**
 * 경력 파일 Neo4j 지식그래프 반영 상태 조회(API-025) 및 실패 재시도(API-026) API (#107, JEV-167).
 *
 * <p>두 엔드포인트 모두 {@code ROLE_HR} 전용이며 비 HR 역할은 {@code 403 Forbidden}으로 차단된다.
 */
@RestController
@RequestMapping("/api/v1/profile-files")
@PreAuthorize("hasRole('HR')")
public class ProfileGraphSyncController {

    private final ProfileGraphSyncService graphSyncService;

    public ProfileGraphSyncController(ProfileGraphSyncService graphSyncService) {
        this.graphSyncService = graphSyncService;
    }

    /** API-025: 경력 파일 Neo4j 그래프 반영 상태 조회. */
    @GetMapping("/{fileId}/graph-sync")
    public GraphSyncStatusResponse getGraphSyncStatus(@PathVariable String fileId) {
        return graphSyncService.getGraphSyncStatus(fileId);
    }

    /** API-026: AI 재파싱 없이 Neo4j 그래프 투영만 단독 재시도 (202 Accepted). */
    @PostMapping("/{fileId}/graph-sync-retries")
    @ResponseStatus(HttpStatus.ACCEPTED)
    public GraphSyncRetryResponse retryGraphSync(@PathVariable String fileId) {
        return graphSyncService.retryGraphSync(fileId);
    }
}
