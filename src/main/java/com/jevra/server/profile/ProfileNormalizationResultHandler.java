package com.jevra.server.profile;

import com.jevra.server.ai.dto.AiNormalizeResponse;

/**
 * AI 정규화 성공 직후 후속 영속화 확장 지점.
 *
 * <p>{@link ProfileNormalizationService}의 성공 상태 전이 트랜잭션 안에서 호출되므로,
 * 후속 이슈(#64: {@code source_row}·{@code decision_log}·{@code review_cluster} 저장)는
 * 이 인터페이스를 구현한 빈을 등록하면 상태 갱신과 단일 트랜잭션으로 원자적 반영된다.
 */
@FunctionalInterface
public interface ProfileNormalizationResultHandler {

    void onNormalized(String fileId, String jobId, String employeeId, AiNormalizeResponse response);
}
