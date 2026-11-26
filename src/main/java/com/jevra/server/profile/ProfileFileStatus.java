package com.jevra.server.profile;

/**
 * 업로드된 경력 파일의 BE 표준 처리 상태.
 */
public enum ProfileFileStatus {
    QUEUED,
    PROCESSING,
    REVIEW_REQUIRED,
    COMPLETED,
    FAILED
}
