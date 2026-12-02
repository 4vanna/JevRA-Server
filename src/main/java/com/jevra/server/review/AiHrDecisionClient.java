package com.jevra.server.review;

import java.util.List;
import java.util.Map;

/**
 * AI 서버 HR 확정 결과 전달 클라이언트 ({@code POST /api/v1/normalize/hr-decisions}, AI-002).
 */
public interface AiHrDecisionClient {

    /**
     * HR이 확정/제외한 판정 목록을 AI 서버로 전달하고 생성된 별칭 메타({@code aliases[]})를 반환받는다.
     *
     * <p>실제 호출이 실패해도 이미 커밋된 BE HR 확정을 롤백하지 않도록 구현체에서 안전하게 처리한다.
     */
    AiHrDecisionResponse submitDecisions(List<AiHrDecisionItem> decisions);

    /** AI-002 요청 단건 ({@code mention}, {@code decision}, {@code decidedBy}). */
    record AiHrDecisionItem(
            Map<String, Object> mention,
            String decision,
            String decidedBy
    ) {
    }

    /** AI-002 응답 본문 ({@code saved}, {@code skipped}, {@code aliases}). */
    record AiHrDecisionResponse(
            int saved,
            List<SkippedDecision> skipped,
            List<SyncedAlias> aliases
    ) {
        public AiHrDecisionResponse {
            skipped = skipped == null ? List.of() : List.copyOf(skipped);
            aliases = aliases == null ? List.of() : List.copyOf(aliases);
        }

        public static AiHrDecisionResponse empty() {
            return new AiHrDecisionResponse(0, List.of(), List.of());
        }
    }

    record SkippedDecision(String mentionId, String reason) {
    }

    record SyncedAlias(
            String mentionId,
            String entityType,
            String aliasText,
            String lookupKey,
            String contextKey,
            String standardId
    ) {
    }
}
