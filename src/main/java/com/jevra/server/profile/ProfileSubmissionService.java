package com.jevra.server.profile;

import com.jevra.server.profile.dto.EmployeeProfileMarkdownResponse;
import com.jevra.server.profile.dto.LatestMarkdownResponse;
import com.jevra.server.profile.dto.ProfileSubmissionCreateResponse;
import com.jevra.server.profile.dto.ProfileSubmissionDetailResponse;
import com.jevra.server.profile.dto.ProfileSubmissionListItem;
import com.jevra.server.profile.dto.ProfileSubmissionListResponse;
import com.jevra.server.profile.storage.ProfileFileStorage;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.HexFormat;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 구성원 최신 경력 Markdown 조회 및 제출·재제출·내 제출 조회 서비스 (API-053~056, #80, JEV-156).
 */
@Service
public class ProfileSubmissionService {

    private static final int MAX_PAGE_SIZE = 100;

    private final ProfileSubmissionRepository submissionRepository;
    private final ProfileFileRepository profileFileRepository;
    private final ProfileFileStorage profileFileStorage;
    private final TransactionTemplate transactionTemplate;
    private final ProfileAccessScope accessScope;

    public ProfileSubmissionService(
            ProfileSubmissionRepository submissionRepository,
            ProfileFileRepository profileFileRepository,
            ProfileFileStorage profileFileStorage,
            TransactionTemplate transactionTemplate,
            ProfileAccessScope accessScope
    ) {
        this.submissionRepository = submissionRepository;
        this.profileFileRepository = profileFileRepository;
        this.profileFileStorage = profileFileStorage;
        this.transactionTemplate = transactionTemplate;
        this.accessScope = accessScope;
    }

    /**
     * 다른 구성원의 승인(활성) 경력 Markdown 조회 (#119, JEV-173). 그래프 노드 상세의 경력 기술서 전체 보기에 쓴다.
     *
     * <p>진행 중인 제출본은 본인·검토자 화면에서만 보므로 여기서는 활성 {@code profile_file} 원본만 반환한다.
     * 조회 범위는 그래프·직원 상세와 같다: {@code HR}·{@code PM} 전사, {@code TEAM_LEAD} 팀원과 본인,
     * {@code EMPLOYEE} 본인만. 없는 구성원은 {@code 404}, 범위 밖은 {@code 403}, 승인본이 없으면 {@code markdown = null}.
     */
    @Transactional(readOnly = true)
    public EmployeeProfileMarkdownResponse getEmployeeProfileMarkdown(Jwt principal, String employeeId) {
        String targetId = employeeId == null ? null : employeeId.strip();
        if (targetId == null || targetId.isEmpty()) {
            throw ProfileFileException.badRequest("CLIENT_VALIDATION_ERROR", "employeeId는 필수입니다.");
        }
        if (!profileFileRepository.employeeExists(targetId)) {
            throw ProfileFileException.employeeNotFound(targetId);
        }
        if (!accessScope.resolve(principal).allows(targetId)) {
            throw ProfileFileException.forbidden("해당 구성원의 경력 기술서에 접근할 권한이 없습니다.");
        }

        return profileFileRepository.findActiveFileForMarkdown(targetId)
                .filter(file -> file.storagePath() != null && !file.storagePath().isBlank())
                .map(file -> new EmployeeProfileMarkdownResponse(
                        targetId,
                        file.fileId(),
                        file.sha256(),
                        new String(profileFileStorage.load(file.storagePath()), StandardCharsets.UTF_8),
                        file.uploadedAt()
                ))
                .orElseGet(() -> new EmployeeProfileMarkdownResponse(targetId, null, null, null, null));
    }

    /**
     * API-053: 로그인 구성원의 최신 경력 Markdown 조회.
     *
     * <ol>
     *   <li>진행 중({@code SUBMITTED}/{@code REVISION_REQUESTED}) 제출 건이 있으면 그 본문({@code SUBMISSION})</li>
     *   <li>없으면 활성({@code is_active = true}) {@code profile_file}의 원본({@code APPROVED})</li>
     *   <li>둘 다 없으면 {@code source = NONE}, {@code markdown = null}</li>
     * </ol>
     */
    @Transactional(readOnly = true)
    public LatestMarkdownResponse getMyLatestMarkdown(Jwt principal) {
        String employeeId = requireLinkedEmployeeId(principal);

        Optional<ProfileSubmissionRepository.InProgressSubmission> inProgress =
                submissionRepository.findLatestInProgressSubmission(employeeId);
        if (inProgress.isPresent()) {
            ProfileSubmissionRepository.InProgressSubmission sub = inProgress.get();
            return new LatestMarkdownResponse(
                    employeeId,
                    LatestMarkdownSource.SUBMISSION,
                    sub.submissionId(),
                    sub.status(),
                    null,
                    sub.sha256(),
                    sub.markdownContent(),
                    sub.updatedAt()
            );
        }

        Optional<ProfileFileRepository.ActiveFileMarkdownRef> activeFile =
                profileFileRepository.findActiveFileForMarkdown(employeeId);
        if (activeFile.isPresent()) {
            ProfileFileRepository.ActiveFileMarkdownRef file = activeFile.get();
            if (file.storagePath() != null && !file.storagePath().isBlank()) {
                byte[] bytes = profileFileStorage.load(file.storagePath());
                String markdown = new String(bytes, StandardCharsets.UTF_8);
                return new LatestMarkdownResponse(
                        employeeId,
                        LatestMarkdownSource.APPROVED,
                        null,
                        null,
                        file.fileId(),
                        file.sha256(),
                        markdown,
                        file.uploadedAt()
                );
            }
        }

        return new LatestMarkdownResponse(
                employeeId,
                LatestMarkdownSource.NONE,
                null,
                null,
                null,
                null,
                null,
                null
        );
    }

    /**
     * API-054: 구성원 경력 제출 및 보완 요청 후 재제출.
     *
     * <p>줄바꿈을 {@code \n}으로 정규화한 UTF-8 바이트로 저장·SHA-256을 계산하므로,
     * 후속 팀장 HR 전송(#81) 시 S3 저장 및 {@code profile_file.sha256}과 정확히 일치한다.
     */
    public ProfileSubmissionCreateResponse submitMarkdown(Jwt principal, String rawMarkdown) {
        String employeeId = requireLinkedEmployeeId(principal);
        long submittedByUserId = ProfileAccessScope.extractUserId(principal);

        String normalizedMarkdown = normalizeAndValidateMarkdown(rawMarkdown);
        byte[] utf8Bytes = normalizedMarkdown.getBytes(StandardCharsets.UTF_8);
        if (utf8Bytes.length > ProfileFileService.MAX_FILE_SIZE_BYTES) {
            throw ProfileFileException.payloadTooLarge("제출 경력 Markdown 크기는 최대 1MiB를 초과할 수 없습니다.");
        }
        String sha256 = sha256Hex(utf8Bytes);

        try {
            ProfileSubmissionCreateResponse created = transactionTemplate.execute(tx -> {
                if (!profileFileRepository.ensureEmployeeExists(employeeId)) {
                    throw ProfileFileException.employeeNotFound(employeeId);
                }
                // 동일 구성원의 동시 제출·업로드 경합을 직렬화한다.
                profileFileRepository.lockEmployee(employeeId);

                Optional<String> pendingId = submissionRepository.findPendingSubmissionId(employeeId);
                if (pendingId.isPresent()) {
                    throw ProfileFileException.submissionAlreadyPending(pendingId.get());
                }

                Optional<String> identicalFileId =
                        profileFileRepository.findNonFailedDuplicateFileId(employeeId, sha256);
                if (identicalFileId.isPresent()) {
                    throw ProfileFileException.submissionIdenticalToApproved(identicalFileId.get());
                }

                String previousSubmissionId = submissionRepository
                        .findLatestRevisionRequestedSubmissionId(employeeId)
                        .orElse(null);
                if (previousSubmissionId != null) {
                    submissionRepository.markRevisionRequestedAsResubmitted(employeeId);
                }

                String submissionId = newId("sub");
                Instant submittedAt = submissionRepository.insertSubmission(
                        submissionId,
                        employeeId,
                        submittedByUserId,
                        previousSubmissionId,
                        normalizedMarkdown,
                        sha256
                );

                return new ProfileSubmissionCreateResponse(
                        submissionId,
                        employeeId,
                        previousSubmissionId,
                        ProfileSubmissionStatus.SUBMITTED,
                        sha256,
                        submittedAt
                );
            });
            if (created == null) {
                throw new IllegalStateException("경력 제출 생성 결과가 비어 있습니다.");
            }
            return created;
        } catch (DuplicateKeyException e) {
            String existingPending = submissionRepository.findPendingSubmissionId(employeeId).orElse(null);
            if (existingPending != null) {
                throw ProfileFileException.submissionAlreadyPending(existingPending);
            }
            throw e;
        }
    }

    /** API-055: 본인 제출 목록 조회. */
    @Transactional(readOnly = true)
    public ProfileSubmissionListResponse listMySubmissions(
            Jwt principal,
            ProfileSubmissionStatus status,
            int page,
            int size
    ) {
        String employeeId = requireLinkedEmployeeId(principal);
        validatePagination(page, size);

        List<ProfileSubmissionListItem> items =
                submissionRepository.findMySubmissions(employeeId, status, page, size);
        long total = submissionRepository.countMySubmissions(employeeId, status);
        return new ProfileSubmissionListResponse(items, page, size, total);
    }

    /** API-056: 본인 제출 상세 조회 (타인 403, 없음 404). */
    @Transactional(readOnly = true)
    public ProfileSubmissionDetailResponse getMySubmissionDetail(Jwt principal, String submissionId) {
        String employeeId = requireLinkedEmployeeId(principal);
        ProfileSubmissionDetailResponse detail = submissionRepository.findDetailById(submissionId)
                .orElseThrow(() -> ProfileFileException.submissionNotFound(submissionId));
        if (!employeeId.equals(detail.employeeId())) {
            throw ProfileFileException.forbidden("본인의 경력 제출 건만 조회할 수 있습니다.");
        }
        return detail;
    }

    private static String requireLinkedEmployeeId(Jwt principal) {
        String employeeId = ProfileAccessScope.extractEmployeeId(principal);
        if (employeeId == null) {
            throw ProfileFileException.userEmployeeNotLinked();
        }
        return employeeId;
    }

    private static String normalizeAndValidateMarkdown(String rawMarkdown) {
        if (rawMarkdown == null || rawMarkdown.isBlank()) {
            throw ProfileFileException.badRequest("CLIENT_VALIDATION_ERROR", "제출할 경력 Markdown 내용이 비어 있습니다.");
        }
        if (rawMarkdown.indexOf('\0') >= 0) {
            throw ProfileFileException.badRequest(
                    "INVALID_UTF8_ENCODING",
                    "바이너리(NUL) 문자가 포함된 본문은 제출할 수 없습니다."
            );
        }
        String normalized = rawMarkdown.replace("\r\n", "\n").replace("\r", "\n");
        if (normalized.isBlank()) {
            throw ProfileFileException.badRequest("CLIENT_VALIDATION_ERROR", "제출할 경력 Markdown 내용이 비어 있습니다.");
        }
        return normalized;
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

    private static String sha256Hex(byte[] content) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(content);
            return HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 알고리즘을 사용할 수 없습니다.", e);
        }
    }

    private static String newId(String prefix) {
        return prefix + "-" + UUID.randomUUID().toString().replace("-", "");
    }
}
