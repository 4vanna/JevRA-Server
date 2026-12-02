package com.jevra.server.profile;

/** AI 처리 잡 실행 상태 ({@code processing_job.status}). */
public enum ProcessingJobStatus {
    QUEUED,
    RUNNING,
    SUCCEEDED,
    FAILED
}
