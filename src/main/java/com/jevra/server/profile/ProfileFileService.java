package com.jevra.server.profile;

import com.jevra.server.profile.dto.ProcessingJobRetryResponse;
import com.jevra.server.profile.dto.ProfileFileDetailResponse;
import com.jevra.server.profile.dto.ProfileFileListItem;
import com.jevra.server.profile.dto.ProfileFileListResponse;
import com.jevra.server.profile.dto.ProfileFileUploadResponse;
import com.jevra.server.profile.storage.ProfileFileStorage;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.CharBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.multipart.MultipartFile;

/**
 * 경력 Markdown 파일 업로드·원본 저장·처리 상태 조회 서비스 (API-017, API-019, API-020).
 *
 * <p>{@link #registerMarkdownFile}는 향후 AI 정규화 트리거(#32) 및 팀장 HR 전송(#81)에서도
 * 재사용할 수 있도록 컨트롤러 요청 객체와 분리되어 있다.
 */
@Service
public class ProfileFileService {

    public static final long MAX_FILE_SIZE_BYTES = 1024L * 1024L;

    private static final Logger log = LoggerFactory.getLogger(ProfileFileService.class);
    private static final Pattern EMPLOYEE_ID_PATTERN = Pattern.compile("[A-Za-z0-9_-]{1,64}");
    private static final Set<String> ALLOWED_CONTENT_TYPES = Set.of(
            "text/markdown",
            "text/x-markdown",
            "text/plain",
            "application/octet-stream"
    );
    private static final int MAX_PAGE_SIZE = 100;

    private final ProfileFileRepository repository;
    private final ProfileFileStorage storage;
    private final ProfileAccessScope accessScope;
    private final TransactionTemplate transactionTemplate;
    private final ProfileNormalizationService normalizationService;

    public ProfileFileService(
            ProfileFileRepository repository,
            ProfileFileStorage storage,
            ProfileAccessScope accessScope,
            TransactionTemplate transactionTemplate,
            ProfileNormalizationService normalizationService
    ) {
        this.repository = repository;
        this.storage = storage;
        this.accessScope = accessScope;
        this.transactionTemplate = transactionTemplate;
        this.normalizationService = normalizationService;
    }

    /**
     * API-017: multipart 경력 Markdown 파일 업로드.
     * 요청에 {@code employeeId}가 전달되면 그 값을 쓰고, 생략되면 로그인 토큰의 {@code employeeId}를 사용한다.
     */
    public ProfileFileUploadResponse uploadMarkdown(
            MultipartFile file,
            String requestedEmployeeId,
            Jwt principal
    ) {
        String employeeId = resolveUploadEmployeeId(requestedEmployeeId, principal);
        long uploadedByUserId = ProfileAccessScope.extractUserId(principal);

        if (file == null || file.isEmpty()) {
            throw ProfileFileException.badRequest(
                    "CLIENT_VALIDATION_ERROR",
                    "업로드할 경력 Markdown 파일(.md)이 비어 있습니다."
            );
        }

        String fileName = validateAndExtractFileName(file);
        validateContentType(file.getContentType());

        if (file.getSize() > MAX_FILE_SIZE_BYTES) {
            throw ProfileFileException.payloadTooLarge("업로드 파일 크기는 최대 1MiB를 초과할 수 없습니다.");
        }

        byte[] content = readBytes(file);
        return registerMarkdownFile(employeeId, fileName, content, uploadedByUserId);
    }

    /**
     * 경력 Markdown 원본 바이트를 검증·저장하고 {@code profile_file}과 {@code processing_job}을
     * 단일 트랜잭션으로 생성한 뒤, 커밋이 완료되면 비동기 AI 정규화를 시작한다.
     * DB 커밋 실패 시 저장한 원본 객체를 보상 삭제한다.
     *
     * <p>컨트롤러 업로드(API-017)뿐 아니라 팀장 HR 전송(#81) 등 내부 서비스에서도 공통으로 호출한다.
     */
    public ProfileFileUploadResponse registerMarkdownFile(
            String employeeId,
            String fileName,
            byte[] content,
            long uploadedByUserId
    ) {
        validateEmployeeId(employeeId);
        validateMarkdownContent(content);

        String sha256 = markdownContentSha256(content);

        // S3 저장 전 사전 중복 확인 (불필요한 스토리지 쓰기 방지)
        Optional<String> existingBeforeSave = repository.findNonFailedDuplicateFileId(employeeId, sha256);
        if (existingBeforeSave.isPresent()) {
            throw ProfileFileException.duplicateFile(existingBeforeSave.get());
        }

        // 명단에도 계정에도 없는 ID(오타 등)는 원본 저장 전에 막는다
        if (!repository.isKnownEmployee(employeeId)) {
            throw ProfileFileException.employeeNotFound(employeeId);
        }

        String fileId = newId("file");
        String jobId = newId("job");
        String storagePath = storage.save(employeeId, fileId, content);

        ProfileFileUploadResponse response;
        try {
            response = transactionTemplate.execute(status -> {
                if (!repository.ensureEmployeeExists(employeeId)) {
                    throw ProfileFileException.employeeNotFound(employeeId);
                }
                repository.lockEmployee(employeeId);

                Optional<String> existingInTx = repository.findNonFailedDuplicateFileId(employeeId, sha256);
                if (existingInTx.isPresent()) {
                    throw ProfileFileException.duplicateFile(existingInTx.get());
                }

                int nextVersion = repository.nextVersion(employeeId);
                Instant uploadedAt = repository.insertProfileFile(
                        fileId,
                        employeeId,
                        ProfileFileInputKind.MARKDOWN,
                        fileName,
                        storagePath,
                        sha256,
                        nextVersion,
                        ProfileFileStatus.QUEUED,
                        false,
                        uploadedByUserId
                );
                repository.insertProcessingJob(
                        jobId,
                        fileId,
                        1,
                        ProcessingJobStatus.QUEUED,
                        GraphSyncStatus.NOT_REQUESTED
                );

                return new ProfileFileUploadResponse(
                        fileId,
                        employeeId,
                        nextVersion,
                        ProfileFileStatus.QUEUED,
                        false,
                        jobId,
                        GraphSyncStatus.NOT_REQUESTED,
                        0,
                        uploadedAt
                );
            });
        } catch (DuplicateKeyException e) {
            deleteQuietly(storagePath);
            String existingId = repository.findNonFailedDuplicateFileId(employeeId, sha256).orElse(null);
            if (existingId != null) {
                throw ProfileFileException.duplicateFile(existingId);
            }
            throw e;
        } catch (RuntimeException e) {
            deleteQuietly(storagePath);
            throw e;
        }

        // DB 커밋 완료 후 별도 스레드 풀에서 AI 정규화 비동기 시작
        normalizationService.enqueueAfterCommit(response.fileId(), response.latestJobId());
        return response;
    }

    @Transactional(readOnly = true)
    public ProfileFileListResponse listFiles(
            Jwt principal,
            String employeeId,
            ProfileFileStatus status,
            int page,
            int size
    ) {
        if (page < 0) {
            throw ProfileFileException.badRequest("CLIENT_VALIDATION_ERROR", "page는 0 이상이어야 합니다.");
        }
        if (size < 1 || size > MAX_PAGE_SIZE) {
            throw ProfileFileException.badRequest(
                    "CLIENT_VALIDATION_ERROR",
                    "size는 1 이상 " + MAX_PAGE_SIZE + " 이하이어야 합니다."
            );
        }

        ProfileAccessScope.Scope scope = accessScope.resolve(principal);
        List<ProfileFileListItem> items = repository.findFiles(scope, employeeId, status, page, size);
        long total = repository.countFiles(scope, employeeId, status);
        return new ProfileFileListResponse(items, page, size, total);
    }

    @Transactional(readOnly = true)
    public ProfileFileDetailResponse getFileDetail(Jwt principal, String fileId) {
        ProfileFileDetailResponse detail = repository.findDetailById(fileId)
                .orElseThrow(() -> ProfileFileException.notFound(fileId));

        ProfileAccessScope.Scope scope = accessScope.resolve(principal);
        if (!scope.allows(detail.employeeId())) {
            throw ProfileFileException.forbidden("해당 구성원의 경력 파일에 접근할 권한이 없습니다.");
        }
        return detail;
    }

    /**
     * API-022: 일시적 오류로 실패({@code FAILED})한 경력 파일에 대해 새 {@code processing_job}({@code attempt + 1})을
     * 생성하고 비동기 재정규화를 시작한다.
     *
     * <ul>
     *   <li>진행 중({@code QUEUED}/{@code PROCESSING}) 또는 이미 완료·검토 대기({@code REVIEW_REQUIRED}/{@code COMPLETED})
     *       상태이면 {@code 409 CLIENT_JOB_CONFLICT}를 반환한다.</li>
     *   <li>파일 형식 오류 등 재시도 불가({@code failure_retryable = false})로 실패한 파일은
     *       {@code 400 REPROCESS_NOT_RETRYABLE}을 반환한다.</li>
     * </ul>
     */
    public ProcessingJobRetryResponse requestReprocessing(String fileId) {
        ProcessingJobRetryResponse response;
        try {
            response = transactionTemplate.execute(status -> {
                ProfileFileRepository.FileOwnerRef owner = repository.findFileOwner(fileId)
                        .orElseThrow(() -> ProfileFileException.notFound(fileId));
                // 업로드·성공 전이와 동일한 잠금 순서(employee -> profile_file)를 유지해 교착을 방지한다.
                repository.lockEmployee(owner.employeeId());

                ProfileFileRepository.ReprocessableFile file = repository.lockFileForReprocessing(fileId)
                        .orElseThrow(() -> ProfileFileException.notFound(fileId));

                Optional<String> activeJobId = repository.findActiveJobId(fileId);
                if (activeJobId.isPresent()) {
                    throw ProfileFileException.activeJobConflict(fileId, activeJobId.get());
                }
                if (file.status() == ProfileFileStatus.QUEUED || file.status() == ProfileFileStatus.PROCESSING) {
                    throw ProfileFileException.activeJobConflict(fileId, null);
                }
                if (file.status() != ProfileFileStatus.FAILED) {
                    throw ProfileFileException.reprocessStateConflict(fileId, file.status());
                }

                Optional<ProfileFileRepository.LatestJobRetryInfo> latestJob = repository.findLatestJobRetryInfo(fileId);
                if (latestJob.isPresent() && Boolean.FALSE.equals(latestJob.get().failureRetryable())) {
                    throw ProfileFileException.badRequest(
                            "REPROCESS_NOT_RETRYABLE",
                            "재시도할 수 없는 오류로 실패한 파일입니다. 원본 Markdown 파일을 수정한 뒤 다시 업로드해 주세요."
                    );
                }

                if (file.inputKind() != ProfileFileInputKind.MARKDOWN
                        || file.storagePath() == null
                        || file.storagePath().isBlank()) {
                    throw ProfileFileException.badRequest(
                            "REPROCESS_NOT_SUPPORTED",
                            "원본 Markdown 파일이 없어 재처리할 수 없습니다."
                    );
                }

                Optional<String> duplicate = repository.findNonFailedDuplicateFileId(
                        file.employeeId(),
                        file.sha256()
                );
                if (duplicate.isPresent()) {
                    throw ProfileFileException.duplicateFile(duplicate.get());
                }

                int nextAttempt = repository.nextAttempt(fileId);
                String jobId = newId("job");
                Instant deadlineAt = repository.requeueFileAndInsertJob(fileId, jobId, nextAttempt);

                return new ProcessingJobRetryResponse(
                        jobId,
                        file.fileId(),
                        file.employeeId(),
                        nextAttempt,
                        0,
                        ProcessingJobStatus.QUEUED,
                        ProfileFileStatus.QUEUED,
                        GraphSyncStatus.NOT_REQUESTED,
                        deadlineAt
                );
            });
        } catch (DuplicateKeyException e) {
            Optional<String> activeJobId = repository.findActiveJobId(fileId);
            if (activeJobId.isPresent()) {
                throw ProfileFileException.activeJobConflict(fileId, activeJobId.get());
            }
            throw e;
        }

        if (response == null) {
            throw new IllegalStateException("재처리 작업 생성 결과가 비어 있습니다.");
        }
        normalizationService.enqueueAfterCommit(response.fileId(), response.jobId());
        return response;
    }

    private String resolveUploadEmployeeId(String requestedEmployeeId, Jwt principal) {
        String candidate = (requestedEmployeeId != null && !requestedEmployeeId.isBlank())
                ? requestedEmployeeId.trim()
                : ProfileAccessScope.extractEmployeeId(principal);
        if (candidate == null) {
            throw ProfileFileException.userEmployeeNotLinked();
        }
        validateEmployeeId(candidate);
        return candidate;
    }

    private static void validateEmployeeId(String employeeId) {
        if (employeeId == null || !EMPLOYEE_ID_PATTERN.matcher(employeeId).matches()) {
            throw ProfileFileException.badRequest(
                    "CLIENT_VALIDATION_ERROR",
                    "employeeId는 영문·숫자·_·- 1~64자여야 합니다."
            );
        }
    }

    private static String validateAndExtractFileName(MultipartFile file) {
        String raw = file.getOriginalFilename();
        if (raw == null || raw.isBlank()) {
            throw ProfileFileException.unsupportedMediaType("Markdown(.md) 파일만 업로드할 수 있습니다.");
        }
        String fileName;
        try {
            Path fileNamePath = Path.of(raw.replace('\\', '/')).getFileName();
            fileName = fileNamePath == null ? "" : fileNamePath.toString().trim();
        } catch (InvalidPathException e) {
            throw ProfileFileException.unsupportedMediaType("유효하지 않은 파일명입니다.");
        }
        if (fileName.isEmpty() || !fileName.toLowerCase(Locale.ROOT).endsWith(".md")) {
            throw ProfileFileException.unsupportedMediaType("Markdown(.md) 형식의 파일만 업로드할 수 있습니다.");
        }
        return fileName;
    }

    private static void validateContentType(String contentType) {
        if (contentType == null || contentType.isBlank()) {
            return;
        }
        int semicolon = contentType.indexOf(';');
        String mediaType = (semicolon >= 0 ? contentType.substring(0, semicolon) : contentType)
                .trim()
                .toLowerCase(Locale.ROOT);
        if (!ALLOWED_CONTENT_TYPES.contains(mediaType)) {
            throw ProfileFileException.unsupportedMediaType(
                    "지원하지 않는 Content-Type입니다. Markdown(.md) 파일만 업로드할 수 있습니다: " + mediaType
            );
        }
    }

    private static byte[] readBytes(MultipartFile file) {
        try {
            return file.getBytes();
        } catch (IOException e) {
            throw ProfileFileException.badRequest("CLIENT_VALIDATION_ERROR", "업로드 파일을 읽을 수 없습니다.");
        }
    }

    private static void validateMarkdownContent(byte[] content) {
        if (content == null || content.length == 0) {
            throw ProfileFileException.badRequest("CLIENT_VALIDATION_ERROR", "파일 내용이 비어 있습니다.");
        }
        if (content.length > MAX_FILE_SIZE_BYTES) {
            throw ProfileFileException.payloadTooLarge("업로드 파일 크기는 최대 1MiB를 초과할 수 없습니다.");
        }
        for (byte b : content) {
            if (b == 0) {
                throw ProfileFileException.badRequest(
                        "INVALID_UTF8_ENCODING",
                        "바이너리(NUL) 문자가 포함된 파일은 업로드할 수 없습니다."
                );
            }
        }
        CharBuffer decoded;
        try {
            decoded = StandardCharsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(content));
        } catch (CharacterCodingException e) {
            throw ProfileFileException.badRequest(
                    "INVALID_UTF8_ENCODING",
                    "UTF-8로 인코딩된 Markdown 파일만 업로드할 수 있습니다."
            );
        }
        if (decoded.toString().isBlank()) {
            throw ProfileFileException.badRequest("CLIENT_VALIDATION_ERROR", "파일 내용이 비어 있습니다.");
        }
    }

    /**
     * 중복 확인용 내용 해시. 줄바꿈(CRLF·CR)을 LF로 맞춘 UTF-8 바이트의 SHA-256이다.
     *
     * <p>팀원 제출(API-054)과 같은 기준이라, 윈도우 줄바꿈으로 올린 파일과 같은 내용을 다시 제출해도
     * 같은 내용으로 막힌다. 저장하는 원본 바이트는 바꾸지 않는다.
     * 호출 전에 {@link #validateMarkdownContent(byte[])}로 UTF-8 검증을 마쳐야 한다.
     */
    public static String markdownContentSha256(byte[] content) {
        String text = new String(content, StandardCharsets.UTF_8);
        String normalized = text.replace("\r\n", "\n").replace("\r", "\n");
        return sha256Hex(normalized.getBytes(StandardCharsets.UTF_8));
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

    private void deleteQuietly(String storagePath) {
        try {
            storage.delete(storagePath);
        } catch (RuntimeException deleteEx) {
            log.warn("트랜잭션 롤백 후 경력 원본 파일 보상 삭제 실패 (storagePath={}): {}",
                    storagePath, deleteEx.getMessage());
        }
    }
}
