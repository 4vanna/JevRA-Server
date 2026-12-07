package com.jevra.server.profile;

import java.util.Optional;

/**
 * AI 정규화가 검토 대기 0건({@code COMPLETED})으로 완료되었을 때
 * 확정 경력 투영(트랜잭션 내)과 커밋 후 후속 작업(#56 그래프 동기화 훅 등)을 연결하는 확장 지점 (#103, JEV-166).
 */
@FunctionalInterface
public interface ProfileAutoCompletionHandler {

    /**
     * 성공 상태 전이 트랜잭션 안에서 확정 경력을 투영하고,
     * 커밋 직후 실행할 후속 작업이 있으면 반환한다.
     */
    Optional<Runnable> onAutoCompletedInTx(String fileId);
}
