package com.jevra.server.review;

/**
 * 파일 내 모든 검토 대기 건이 확정되어 확정 경력 테이블 반영과 {@code profile_file.status = COMPLETED}
 * 전이가 커밋된 직후 호출되는 포트 인터페이스 (#65 → #56 Neo4j 조건부 반영 훅).
 *
 * <p>호출자는 반드시 PostgreSQL 트랜잭션 커밋 이후에 이 훅을 호출해야 하며,
 * 훅 구현체의 실패가 이미 커밋된 HR 확정을 되돌리지 않아야 한다.
 */
public interface ConfirmedCareerHook {

    void onCareerConfirmed(ConfirmedCareerEvent event);

    /**
     * 확정 완료 이벤트 메타데이터.
     *
     * @param fileId              확정 완료된 {@code profile_file.id}
     * @param employeeId          대상 구성원 {@code employee.id}
     * @param latestJobId         최신 {@code processing_job.id} (없으면 {@code null})
     * @param graphTargetRevision 반영 목표 그래프 리비전
     */
    record ConfirmedCareerEvent(
            String fileId,
            String employeeId,
            String latestJobId,
            int graphTargetRevision
    ) {
    }
}
