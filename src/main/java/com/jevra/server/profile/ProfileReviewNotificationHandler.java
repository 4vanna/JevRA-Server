package com.jevra.server.profile;

/**
 * AI 정규화가 HR 검토 대기({@code REVIEW_REQUIRED})로 커밋된 직후
 * 후속 알림(예: Slack HR 채널 통지)을 연결하는 확장 지점 (#167, JEV-240).
 */
@FunctionalInterface
public interface ProfileReviewNotificationHandler {

    /**
     * 상태 전이 트랜잭션 커밋 후 호출된다. 구현체는 예외를 밖으로 전파하지 않아야 한다.
     */
    void onReviewRequiredAfterCommit(String fileId, String jobId, String employeeId, int version);
}
