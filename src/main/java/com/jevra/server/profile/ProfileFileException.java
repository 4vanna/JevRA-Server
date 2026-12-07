package com.jevra.server.profile;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.http.HttpStatus;

/** 경력 파일 업로드·조회 API 도메인 예외. ProblemDetail의 code 및 확장 속성(예: existingFileId)을 함께 전달한다. */
public class ProfileFileException extends RuntimeException {

    private final HttpStatus status;
    private final String code;
    private final Map<String, Object> properties;

    public ProfileFileException(HttpStatus status, String code, String message) {
        this(status, code, message, Map.of());
    }

    public ProfileFileException(
            HttpStatus status,
            String code,
            String message,
            Map<String, Object> properties
    ) {
        super(message);
        this.status = status;
        this.code = code;
        this.properties = properties == null || properties.isEmpty()
                ? Map.of()
                : Collections.unmodifiableMap(new LinkedHashMap<>(properties));
    }

    public HttpStatus getStatus() {
        return status;
    }

    public String getCode() {
        return code;
    }

    public Map<String, Object> getProperties() {
        return properties;
    }

    public static ProfileFileException badRequest(String code, String message) {
        return new ProfileFileException(HttpStatus.BAD_REQUEST, code, message);
    }

    public static ProfileFileException userEmployeeNotLinked() {
        return new ProfileFileException(
                HttpStatus.BAD_REQUEST,
                "USER_EMPLOYEE_NOT_LINKED",
                "계정에 연결된 구성원 ID(employeeId)가 없습니다."
        );
    }

    public static ProfileFileException employeeNotFound(String employeeId) {
        return new ProfileFileException(
                HttpStatus.NOT_FOUND,
                "EMPLOYEE_NOT_FOUND",
                "등록된 구성원이 아니고 연결된 계정도 없는 employeeId입니다: " + employeeId
        );
    }

    public static ProfileFileException forbidden(String message) {
        return new ProfileFileException(HttpStatus.FORBIDDEN, "AUTH_FORBIDDEN", message);
    }

    public static ProfileFileException notFound(String fileId) {
        return new ProfileFileException(
                HttpStatus.NOT_FOUND,
                "PROFILE_FILE_NOT_FOUND",
                "경력 파일을 찾을 수 없습니다: " + fileId
        );
    }

    public static ProfileFileException activeJobConflict(String fileId, String activeJobId) {
        Map<String, Object> props = new LinkedHashMap<>();
        if (fileId != null) {
            props.put("fileId", fileId);
        }
        if (activeJobId != null) {
            props.put("activeJobId", activeJobId);
        }
        return new ProfileFileException(
                HttpStatus.CONFLICT,
                "CLIENT_JOB_CONFLICT",
                "이미 진행 중(QUEUED/RUNNING)인 처리 작업이 있어 재처리를 요청할 수 없습니다.",
                props
        );
    }

    public static ProfileFileException reprocessStateConflict(String fileId, ProfileFileStatus currentStatus) {
        Map<String, Object> props = new LinkedHashMap<>();
        if (fileId != null) {
            props.put("fileId", fileId);
        }
        if (currentStatus != null) {
            props.put("fileStatus", currentStatus.name());
        }
        return new ProfileFileException(
                HttpStatus.CONFLICT,
                "CLIENT_JOB_CONFLICT",
                "실패(FAILED) 상태의 경력 파일만 재처리할 수 있습니다. 현재 상태: " + currentStatus,
                props
        );
    }

    public static ProfileFileException duplicateFile(String existingFileId) {
        Map<String, Object> props = new LinkedHashMap<>();
        if (existingFileId != null) {
            props.put("existingFileId", existingFileId);
        }
        return new ProfileFileException(
                HttpStatus.CONFLICT,
                "CLIENT_DUPLICATE_FILE",
                "동일한 내용의 경력 파일이 이미 등록되어 있습니다.",
                props
        );
    }

    public static ProfileFileException payloadTooLarge(String message) {
        return new ProfileFileException(HttpStatus.CONTENT_TOO_LARGE, "PAYLOAD_TOO_LARGE", message);
    }

    public static ProfileFileException unsupportedMediaType(String message) {
        return new ProfileFileException(HttpStatus.UNSUPPORTED_MEDIA_TYPE, "UNSUPPORTED_MEDIA_TYPE", message);
    }

    public static ProfileFileException submissionNotFound(String submissionId) {
        return new ProfileFileException(
                HttpStatus.NOT_FOUND,
                "SUBMISSION_NOT_FOUND",
                "경력 제출 건을 찾을 수 없습니다: " + submissionId
        );
    }

    public static ProfileFileException submissionAlreadyPending(String existingSubmissionId) {
        Map<String, Object> props = new LinkedHashMap<>();
        if (existingSubmissionId != null) {
            props.put("existingSubmissionId", existingSubmissionId);
        }
        return new ProfileFileException(
                HttpStatus.CONFLICT,
                "SUBMISSION_ALREADY_PENDING",
                "이미 팀장 검토 대기 중인 경력 제출 건이 있습니다.",
                props
        );
    }

    public static ProfileFileException submissionIdenticalToApproved(String existingFileId) {
        Map<String, Object> props = new LinkedHashMap<>();
        if (existingFileId != null) {
            props.put("existingFileId", existingFileId);
        }
        return new ProfileFileException(
                HttpStatus.CONFLICT,
                "SUBMISSION_IDENTICAL_TO_APPROVED",
                "기존에 등록된 경력 파일과 내용이 동일하여 제출할 수 없습니다.",
                props
        );
    }

    public static ProfileFileException submissionInvalidState(
            String submissionId,
            ProfileSubmissionStatus currentStatus
    ) {
        Map<String, Object> props = new LinkedHashMap<>();
        if (submissionId != null) {
            props.put("submissionId", submissionId);
        }
        if (currentStatus != null) {
            props.put("currentStatus", currentStatus.name());
        }
        return new ProfileFileException(
                HttpStatus.CONFLICT,
                "SUBMISSION_INVALID_STATE",
                "검토 대기(SUBMITTED) 상태의 경력 제출 건만 처리할 수 있습니다. 현재 상태: " + currentStatus,
                props
        );
    }

    public static ProfileFileException graphSyncConflict(
            String fileId,
            GraphSyncStatus currentStatus,
            String message
    ) {
        Map<String, Object> props = new LinkedHashMap<>();
        if (fileId != null) {
            props.put("fileId", fileId);
        }
        if (currentStatus != null) {
            props.put("graphSyncStatus", currentStatus.name());
        }
        return new ProfileFileException(HttpStatus.CONFLICT, "GRAPH_SYNC_CONFLICT", message, props);
    }

    public static ProfileFileException evidenceNotFound(String evidenceId) {
        return new ProfileFileException(
                HttpStatus.NOT_FOUND,
                "EVIDENCE_NOT_FOUND",
                "근거 정보를 찾을 수 없습니다: " + evidenceId
        );
    }

    public static ProfileFileException sourceRowNotFound(String sourceRowId) {
        return new ProfileFileException(
                HttpStatus.NOT_FOUND,
                "SOURCE_ROW_NOT_FOUND",
                "원본 파일 행 정보를 찾을 수 없습니다: " + sourceRowId
        );
    }
}
