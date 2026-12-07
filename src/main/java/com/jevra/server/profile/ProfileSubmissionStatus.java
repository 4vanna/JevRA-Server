package com.jevra.server.profile;

/** {@code profile_submission.status} 상태 열거형 (#80, JEV-156). */
public enum ProfileSubmissionStatus {
    /** 팀장 검토 대기 중. 구성원당 최대 1건만 허용된다. */
    SUBMITTED,
    /** 팀장이 보완을 요청한 상태. 구성원이 재제출할 수 있다. */
    REVISION_REQUESTED,
    /** 보완 요청 건에 대해 새 제출 건을 만들어 닫힌 이력 상태. */
    RESUBMITTED,
    /** 팀장이 승인해 HR 파이프라인({@code profile_file})으로 전송 완료된 상태. */
    APPROVED_TO_HR
}
