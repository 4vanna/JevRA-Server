package com.jevra.server.chat;

import com.jevra.server.ai.AiChatClient;
import com.jevra.server.ai.AiUnavailableException;
import com.jevra.server.ai.dto.AiRankRequest;
import com.jevra.server.ai.dto.AiRankRequest.Candidate;
import com.jevra.server.ai.dto.AiRankResponse.Ranked;
import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/** 조회한 후보를 AI 적합도 순으로 다시 정렬한다. 실패하면 조회 순서를 그대로 쓴다. */
@Component
public class CandidateRanker {
    private static final Logger log = LoggerFactory.getLogger(CandidateRanker.class);
    private static final Set<String> RANKED_INTENTS = Set.of(
            "employee_search", "available_staff", "short_term_support", "similar_experience");

    private final AiChatClient ai;

    public CandidateRanker(AiChatClient ai) {
        this.ai = ai;
    }

    public static boolean ranks(String intent) {
        return RANKED_INTENTS.contains(intent);
    }

    /** @return 후보 전원. 랭킹하지 않았으면 조회 순서 그대로이고 적합도는 null */
    public List<Ranked> rank(String question, LocalDate askedAt, Map<String, Object> query,
                             List<Candidate> candidates) {
        if (candidates.size() < 2 || !(query.get("intent") instanceof String intent)
                || !ranks(intent)) {
            return unranked(candidates);
        }
        try {
            List<Ranked> ranked = ai.rank(new AiRankRequest(question, askedAt, query, candidates)).ranked();
            return complete(ranked, candidates);
        } catch (AiUnavailableException e) {
            log.warn("AI rank failed. Keep the search order.", e);
            return unranked(candidates);
        }
    }

    /** AI 순서를 따르되, 모르는 후보는 버리고 빠진 후보는 조회 순서로 뒤에 붙인다. */
    private static List<Ranked> complete(List<Ranked> ranked, List<Candidate> candidates) {
        var remaining = new LinkedHashMap<String, Ranked>();
        candidates.forEach(candidate -> remaining.put(candidate.employeeId(), unranked(candidate)));
        var ordered = new LinkedHashMap<String, Ranked>();
        for (Ranked item : ranked) {
            if (item != null && remaining.remove(item.employeeId()) != null) {
                ordered.put(item.employeeId(), item);
            }
        }
        ordered.putAll(remaining);
        return List.copyOf(ordered.values());
    }

    private static List<Ranked> unranked(List<Candidate> candidates) {
        return candidates.stream().map(CandidateRanker::unranked).toList();
    }

    private static Ranked unranked(Candidate candidate) {
        return new Ranked(candidate.employeeId(), null, null, List.of(), List.of());
    }
}
