package com.jevra.server.review;

import com.jevra.server.standard.LookupKeys;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * 테스트·로컬 개발용 AI-002 Mock 클라이언트.
 *
 * <p>{@code JevRA-AI/main.py}의 {@code POST /api/v1/normalize/hr-decisions} 응답 형식
 * ({@code saved}, {@code skipped}, {@code aliases[]})을 결정적으로 모사한다.
 */
public class MockAiHrDecisionClient implements AiHrDecisionClient {

    @Override
    public AiHrDecisionResponse submitDecisions(List<AiHrDecisionItem> decisions) {
        if (decisions == null || decisions.isEmpty()) {
            return AiHrDecisionResponse.empty();
        }
        int saved = 0;
        List<SkippedDecision> skipped = new ArrayList<>();
        List<SyncedAlias> aliases = new ArrayList<>();

        for (AiHrDecisionItem item : decisions) {
            Map<String, Object> mention = item.mention();
            String mentionId = text(mention, "mentionId", "mention_id");
            String type = text(mention, "type");
            String raw = text(mention, "raw");
            String key = text(mention, "key");
            if (key == null && raw != null) {
                key = LookupKeys.makeKey(raw);
            }
            if (type == null || key == null || key.isEmpty() || item.decision() == null) {
                skipped.add(new SkippedDecision(mentionId, "BAD_MENTION"));
                continue;
            }
            String contextKey = resolveContextKey(type, mention);
            saved++;
            aliases.add(new SyncedAlias(
                    mentionId,
                    type,
                    raw,
                    key,
                    contextKey,
                    item.decision()
            ));
        }
        return new AiHrDecisionResponse(saved, skipped, aliases);
    }

    @SuppressWarnings("unchecked")
    private static String resolveContextKey(String type, Map<String, Object> mention) {
        Object ctxObj = mention == null ? null : mention.get("context");
        if (!(ctxObj instanceof Map<?, ?> ctx)) {
            return "";
        }
        Map<String, Object> context = (Map<String, Object>) ctx;
        return switch (type) {
            case "MEMBER_SKILL" -> LookupKeys.makeKey(text(context, "category"));
            case "SKILLSET" -> LookupKeys.makeKey(text(context, "job"));
            case "TEAM" -> {
                String start = text(context, "start");
                yield (start != null && start.length() >= 4) ? start.substring(0, 4) : "";
            }
            default -> "";
        };
    }

    private static String text(Map<String, Object> map, String... keys) {
        if (map == null) {
            return null;
        }
        for (String key : keys) {
            Object value = map.get(key);
            if (value instanceof String s && !s.isBlank()) {
                return s.trim();
            }
        }
        return null;
    }
}
