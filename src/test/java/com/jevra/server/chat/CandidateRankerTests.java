package com.jevra.server.chat;

import static org.assertj.core.api.Assertions.assertThat;

import com.jayway.jsonpath.JsonPath;
import com.jevra.server.ai.AiChatClient;
import com.jevra.server.ai.dto.AiRankRequest.Candidate;
import com.jevra.server.ai.dto.AiRankRequest.Project;
import com.jevra.server.ai.dto.AiRankResponse.Ranked;
import java.time.Duration;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

class CandidateRankerTests {
    private final FakeAiServer ai = new FakeAiServer();
    private final CandidateRanker ranker = new CandidateRanker(
            new AiChatClient(ai.url(), Duration.ofSeconds(1), Duration.ofSeconds(1)));

    @AfterEach
    void tearDown() {
        ai.close();
    }

    @Test
    void followsTheAiOrderWithReasons() {
        ai.body = """
                {"ranked": [
                   {"employeeId": "V002", "fitScore": 0.93, "fitLabel": "GOOD",
                    "reasons": [{"field": "skillIds", "standardId": "S001", "name": "Java", "projectIds": ["P0001"]}],
                    "unmet": []},
                   {"employeeId": "V001", "fitScore": 0.2, "fitLabel": "POOR", "reasons": [],
                    "unmet": [{"field": "availability", "reason": "NO_DATA"}]}],
                 "method": "jev"}""";

        List<Ranked> ranked = rank("employee_search", "V001", "V002");

        assertThat(ranked).extracting(Ranked::employeeId).containsExactly("V002", "V001");
        assertThat(ranked.get(0).fitLabel()).isEqualTo("GOOD");
        assertThat(ranked.get(0).reasons().get(0)).containsEntry("name", "Java");
        assertThat(ranked.get(1).unmet().get(0)).containsEntry("reason", "NO_DATA");
        assertThat(ai.lastPath).isEqualTo("/api/v1/chat/rank");
        assertThat((String) JsonPath.read(ai.lastBody, "$.askedAt")).isEqualTo("2026-11-30");
        assertThat((List<?>) JsonPath.read(ai.lastBody, "$.candidates[*].employeeId")).isEqualTo(List.of("V001", "V002"));
        assertThat((String) JsonPath.read(ai.lastBody, "$.candidates[0].projects[0].start")).isEqualTo("2024-01");
        assertThat(ai.lastBody).contains("\"availableFrom\":null");
    }

    @Test
    void keepsEveryCandidateExactlyOnce() {
        ai.body = """
                {"ranked": [{"employeeId": "V003", "fitScore": 0.9, "fitLabel": "GOOD", "reasons": [], "unmet": []},
                            {"employeeId": "V999"}, {"employeeId": "V003"}, null], "method": "jev"}""";

        assertThat(rank("similar_experience", "V001", "V002", "V003"))
                .extracting(Ranked::employeeId).containsExactly("V003", "V001", "V002");
    }

    @Test
    void keepsTheSearchOrderWhenAiFails() {
        for (String body : List.of("not json", "{}", "[]")) {
            ai.body = body;
            assertKeepsOrder();
        }
        ai.status = 500;
        assertKeepsOrder();
        ai.status = 400;
        assertKeepsOrder();
        ai.status = 200;
        ai.delayMillis = 2000;
        assertKeepsOrder();
        ai.close();
        assertKeepsOrder();
    }

    @Test
    void doesNotCallAiWhenRankingIsNotNeeded() {
        assertThat(rank("project_review", "V001", "V002")).hasSize(2);
        assertThat(rank("employee_search", "V001")).hasSize(1);
        assertThat(rank("employee_search")).isEmpty();
        assertThat(ai.calls).isZero();
    }

    private void assertKeepsOrder() {
        assertThat(rank("employee_search", "V001", "V002")).satisfies(ranked -> {
            assertThat(ranked).extracting(Ranked::employeeId).containsExactly("V001", "V002");
            assertThat(ranked).allSatisfy(item -> assertThat(item.fitLabel()).isNull());
        });
    }

    private List<Ranked> rank(String intent, String... employeeIds) {
        return ranker.rank("자바 개발자", LocalDate.of(2026, 11, 30), Map.of("intent", intent),
                List.of(employeeIds).stream().map(id -> new Candidate(id, 9.0, null, List.of(), List.of(), List.of("MS132"),
                        List.of(new Project("P0001", List.of("R05"), List.of("S001"), "2024-01", "2024-12")))).toList());
    }
}
