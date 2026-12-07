package com.jevra.server.profile;

import com.jevra.server.profile.dto.TeamLeadApproveResponse;
import com.jevra.server.profile.dto.TeamLeadRevisionResponse;
import com.jevra.server.profile.dto.TeamLeadSubmissionDetailResponse;
import com.jevra.server.profile.dto.TeamLeadSubmissionListItem;
import com.jevra.server.profile.dto.TeamLeadSubmissionListResponse;
import com.jevra.server.profile.storage.ProfileFileStorage;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 팀장(및 대행 HR) 경력 제출 검토·보완 요청·HR 전송 서비스 (API-057~060, #81, JEV-157).
 */
@Service
public class TeamLeadSubmissionService {

    private static final Logger log = LoggerFactory.getLogger(TeamLeadSubmissionService.class);
    private static final int MAX_PAGE_SIZE = 100;

    private final ProfileSubmissionRepository submissionRepository;
    private final ProfileFileRepository profileFileRepository;
    private final ProfileFileStorage profileFileStorage;
    private final ProfileAccessScope accessScope;
    private final TransactionTemplate transactionTemplate;
    private final ProfileNormalizationService normalizationService;

    public TeamLeadSubmissionService(
            ProfileSubmissionRepository submissionRepository,
            ProfileFileRepository profileFileRepository,
            ProfileFileStorage profileFileStorage,
            ProfileAccessScope accessScope,
            TransactionTemplate transactionTemplate,
            ProfileNormalizationService normalizationService
    ) {
        this.submissionRepository = submissionRepository;
        this.profileFileRepository = profileFileRepository;
        this.profileFileStorage = profileFileStorage;
        this.accessScope = accessScope;
        this.transactionTemplate = transactionTemplate;
        this.normalizationService = normalizationService;
    }

    /** API-057: 담당 팀원(HR은 전사) 경력 제출 목록 조회. */
    @Transactional(readOnly = true)
    public TeamLeadSubmissionListResponse listSubmissions(
            Jwt principal,
            ProfileSubmissionStatus status,
            String employeeId,
            int page,
            int size
    ) {
        validatePagination(page, size);
        ProfileAccessScope.Scope scope = accessScope.resolveSubmissionReviewScope(principal);

        String trimmedEmployeeId = (employeeId == null || employeeId.isBlank()) ? null : employeeId.trim();
        if (trimmedEmployeeId != null && !scope.allows(trimmedEmployeeId)) {
            throw ProfileFileException.forbidden("담당 팀원의 경력 제출만 조회할 수 있습니다.");
        }

        List<TeamLeadSubmissionListItem> items =
                submissionRepository.findReviewSubmissions(scope, status, trimmedEmployeeId, page, size);
        long total = submissionRepository.countReviewSubmissions(scope, status, trimmedEmployeeId);
        return new TeamLeadSubmissionListResponse(items, page, size, total);
    }

    /** API-058: 담당 팀원 경력 제출 상세 조회 (제출본 + 비교용 활성 승인본). */
    @Transactional(readOnly = true)
    public TeamLeadSubmissionDetailResponse getSubmissionDetail(Jwt principal, String submissionId) {
        ProfileAccessScope.Scope scope = accessScope.resolveSubmissionReviewScope(principal);
        ProfileSubmissionRepository.TeamLeadDetailRow row = submissionRepository.findReviewDetailById(submissionId)
                .orElseThrow(() -> ProfileFileException.submissionNotFound(submissionId));
        if (!scope.allows(row.employeeId())) {
            throw ProfileFileException.forbidden("담당 팀원의 경력 제출만 조회할 수 있습니다.");
        }

        String approvedMarkdown = null;
        String approvedFileId = null;
        Optional<ProfileFileRepository.ActiveFileMarkdownRef> activeFile =
                profileFileRepository.findActiveFileForMarkdown(row.employeeId());
        if (activeFile.isPresent()) {
            ProfileFileRepository.ActiveFileMarkdownRef file = activeFile.get();
            if (file.storagePath() != null && !file.storagePath().isBlank()) {
                byte[] bytes = profileFileStorage.load(file.storagePath());
                approvedMarkdown = new String(bytes, StandardCharsets.UTF_8);
                approvedFileId = file.fileId();
            }
        }

        return new TeamLeadSubmissionDetailResponse(
                row.submissionId(),
                row.employeeId(),
                row.employeeName(),
                row.teamName(),
                row.status(),
                row.revisionReason(),
                row.levelGrantReason(),
                row.submittedAt(),
                row.reviewedAt(),
                row.markdownContent(),
                approvedMarkdown,
                approvedFileId
        );
    }

    /** API-059: 보완 요청 ({@code SUBMITTED} -> {@code REVISION_REQUESTED}). */
    public TeamLeadRevisionResponse requestRevision(Jwt principal, String submissionId, String rawReason) {
        ProfileAccessScope.Scope scope = accessScope.resolveSubmissionReviewScope(principal);
        long reviewerUserId = ProfileAccessScope.extractUserId(principal);

        if (rawReason == null || rawReason.isBlank()) {
            throw ProfileFileException.badRequest("CLIENT_VALIDATION_ERROR", "보완 요청 사유(reason)는 필수입니다.");
        }
        String reason = rawReason.trim();

        TeamLeadRevisionResponse response = transactionTemplate.execute(tx -> {
            ProfileSubmissionRepository.ReviewableSubmission locked = submissionRepository
                    .lockSubmissionForUpdate(submissionId)
                    .orElseThrow(() -> ProfileFileException.submissionNotFound(submissionId));
            if (!scope.allows(locked.employeeId())) {
                throw ProfileFileException.forbidden("담당 팀원의 경력 제출만 보완 요청할 수 있습니다.");
            }
            if (locked.status() != ProfileSubmissionStatus.SUBMITTED) {
                throw ProfileFileException.submissionInvalidState(submissionId, locked.status());
            }
            Instant reviewedAt = submissionRepository.markRevisionRequested(submissionId, reason, reviewerUserId);
            return new TeamLeadRevisionResponse(
                    submissionId,
                    ProfileSubmissionStatus.REVISION_REQUESTED,
                    reason,
                    reviewedAt
            );
        });
        if (response == null) {
            throw new IllegalStateException("보완 요청 처리 결과가 비어 있습니다.");
        }
        return response;
    }

    /**
     * API-060: HR 전송 승인 ({@code SUBMITTED} -> {@code APPROVED_TO_HR}).
     *
     * <p>S3에 제출 본문 바이트를 저장한 뒤 단일 트랜잭션으로 {@code profile_file}·{@code processing_job} 생성 및
     * 제출 건 갱신을 수행한다. DB 롤백 시 저장한 S3 객체를 보상 삭제하며, 커밋 후 비동기 정규화를 시작한다.
     */
    public TeamLeadApproveResponse approveAndForwardToHr(
            Jwt principal,
            String submissionId,
            String rawLevelGrantReason
    ) {
        ProfileAccessScope.Scope scope = accessScope.resolveSubmissionReviewScope(principal);
        long reviewerUserId = ProfileAccessScope.extractUserId(principal);
        String levelGrantReason = (rawLevelGrantReason == null || rawLevelGrantReason.isBlank())
                ? null
                : rawLevelGrantReason.trim();

        // 불필요한 S3 쓰기를 막기 위한 잠금 전 사전 검증
        ProfileSubmissionRepository.ReviewableSubmission preCheck = submissionRepository
                .findSubmissionForReview(submissionId)
                .orElseThrow(() -> ProfileFileException.submissionNotFound(submissionId));
        if (!scope.allows(preCheck.employeeId())) {
            throw ProfileFileException.forbidden("담당 팀원의 경력 제출만 HR로 전송할 수 있습니다.");
        }
        if (preCheck.status() != ProfileSubmissionStatus.SUBMITTED) {
            throw ProfileFileException.submissionInvalidState(submissionId, preCheck.status());
        }

        byte[] markdownBytes = preCheck.markdownContent().getBytes(StandardCharsets.UTF_8);
        String sha256 = ProfileFileService.markdownContentSha256(markdownBytes);
        Optional<String> duplicateBeforeSave =
                profileFileRepository.findNonFailedDuplicateFileId(preCheck.employeeId(), sha256);
        if (duplicateBeforeSave.isPresent()) {
            throw ProfileFileException.duplicateFile(duplicateBeforeSave.get());
        }

        String fileId = newId("file");
        String jobId = newId("job");
        String storagePath = profileFileStorage.save(preCheck.employeeId(), fileId, markdownBytes);

        TeamLeadApproveResponse response;
        try {
            response = transactionTemplate.execute(tx -> {
                // 교착 방지: ProfileFileService·ProfileSubmissionService와 동일한 잠금 순서(employee -> submission)
                profileFileRepository.lockEmployee(preCheck.employeeId());
                ProfileSubmissionRepository.ReviewableSubmission locked = submissionRepository
                        .lockSubmissionForUpdate(submissionId)
                        .orElseThrow(() -> ProfileFileException.submissionNotFound(submissionId));
                if (!scope.allows(locked.employeeId())) {
                    throw ProfileFileException.forbidden("담당 팀원의 경력 제출만 HR로 전송할 수 있습니다.");
                }
                if (locked.status() != ProfileSubmissionStatus.SUBMITTED) {
                    throw ProfileFileException.submissionInvalidState(submissionId, locked.status());
                }

                Optional<String> duplicateInTx =
                        profileFileRepository.findNonFailedDuplicateFileId(locked.employeeId(), sha256);
                if (duplicateInTx.isPresent()) {
                    throw ProfileFileException.duplicateFile(duplicateInTx.get());
                }

                int nextVersion = profileFileRepository.nextVersion(locked.employeeId());
                Instant approvedAt = Instant.now().truncatedTo(ChronoUnit.MICROS);
                profileFileRepository.insertProfileFile(
                        fileId,
                        locked.employeeId(),
                        ProfileFileInputKind.MARKDOWN,
                        locked.employeeId() + ".md",
                        storagePath,
                        sha256,
                        nextVersion,
                        ProfileFileStatus.QUEUED,
                        false,
                        locked.submittedByUserId(),
                        submissionId,
                        approvedAt
                );
                profileFileRepository.insertProcessingJob(
                        jobId,
                        fileId,
                        1,
                        ProcessingJobStatus.QUEUED,
                        GraphSyncStatus.NOT_REQUESTED
                );
                submissionRepository.markApprovedToHr(
                        submissionId,
                        levelGrantReason,
                        fileId,
                        reviewerUserId,
                        approvedAt
                );
                return new TeamLeadApproveResponse(
                        submissionId,
                        ProfileSubmissionStatus.APPROVED_TO_HR,
                        approvedAt,
                        levelGrantReason,
                        fileId,
                        jobId,
                        ProfileFileStatus.QUEUED
                );
            });
        } catch (DuplicateKeyException e) {
            deleteQuietly(storagePath);
            String existingId = profileFileRepository
                    .findNonFailedDuplicateFileId(preCheck.employeeId(), sha256)
                    .orElse(null);
            if (existingId != null) {
                throw ProfileFileException.duplicateFile(existingId);
            }
            throw e;
        } catch (RuntimeException | Error e) {
            deleteQuietly(storagePath);
            throw e;
        }

        if (response == null) {
            deleteQuietly(storagePath);
            throw new IllegalStateException("HR 전송 처리 결과가 비어 있습니다.");
        }

        // DB 커밋 완료 후 비동기 AI 정규화 파이프라인 시작
        normalizationService.enqueueAfterCommit(response.fileId(), response.latestJobId());
        return response;
    }

    private void deleteQuietly(String storagePath) {
        try {
            profileFileStorage.delete(storagePath);
        } catch (RuntimeException deleteEx) {
            log.warn("HR 전송 롤백 후 경력 원본 파일 보상 삭제 실패 (storagePath={}): {}",
                    storagePath, deleteEx.getMessage());
        }
    }

    private static void validatePagination(int page, int size) {
        if (page < 0) {
            throw ProfileFileException.badRequest("CLIENT_VALIDATION_ERROR", "page는 0 이상이어야 합니다.");
        }
        if (size < 1 || size > MAX_PAGE_SIZE) {
            throw ProfileFileException.badRequest(
                    "CLIENT_VALIDATION_ERROR",
                    "size는 1 이상 " + MAX_PAGE_SIZE + " 이하이어야 합니다."
            );
        }
    }

    private static String newId(String prefix) {
        return prefix + "-" + UUID.randomUUID().toString().replace("-", "");
    }
}
