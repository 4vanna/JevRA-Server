package com.jevra.server.profile;

/** API-055·056 내 제출 목록·상세의 HR 파이프라인 반영 상태. */
public enum ProfileReflectionStatus {
    /** 아직 HR 전송 전({@code SUBMITTED}·{@code REVISION_REQUESTED}·{@code RESUBMITTED}). */
    NOT_STARTED,
    /** HR 전송 후 정규화·검토 또는 그래프 반영 진행 중. */
    PROCESSING,
    /** 정규화 완료 및 그래프 반영 완료({@code SYNCED} 또는 더 최신 버전으로 {@code SUPERSEDED}). */
    COMPLETED,
    /** 정규화 또는 그래프 반영 실패. */
    FAILED;

    /**
     * 제출 상태, 연결된 {@code profile_file.status}, 최신 작업 {@code graph_sync_status}를
     * 프론트 표시용 반영 상태로 매핑한다.
     */
    public static ProfileReflectionStatus resolve(
            ProfileSubmissionStatus submissionStatus,
            ProfileFileStatus fileStatus,
            GraphSyncStatus graphSyncStatus
    ) {
        if (submissionStatus != ProfileSubmissionStatus.APPROVED_TO_HR || fileStatus == null) {
            return NOT_STARTED;
        }
        if (fileStatus == ProfileFileStatus.FAILED || graphSyncStatus == GraphSyncStatus.FAILED) {
            return FAILED;
        }
        if (fileStatus == ProfileFileStatus.COMPLETED
                && (graphSyncStatus == GraphSyncStatus.SYNCED || graphSyncStatus == GraphSyncStatus.SUPERSEDED)) {
            return COMPLETED;
        }
        return PROCESSING;
    }
}
