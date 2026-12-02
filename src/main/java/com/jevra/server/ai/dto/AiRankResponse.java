package com.jevra.server.ai.dto;

import java.util.List;
import java.util.Map;

/**
 * 후보 랭킹 응답.
 *
 * @param method jev | rule | fallback
 */
public record AiRankResponse(List<Ranked> ranked, String method) {

    /**
     * @param reasons 충족한 조건
     * @param unmet   못 맞춘 조건
     */
    public record Ranked(
            String employeeId,
            Double fitScore,
            String fitLabel,
            List<Map<String, Object>> reasons,
            List<Map<String, Object>> unmet
    ) {}
}
