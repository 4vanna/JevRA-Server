package com.jevra.server.chat;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.is;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import com.jevra.server.TestcontainersConfiguration;
import com.jevra.server.auth.AccessTokenIssuer;
import com.jevra.server.user.Role;
import com.jevra.server.user.User;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
class ChatApiTests {
    private static final FakeAiServer AI = new FakeAiServer();
    private static final String QUESTION = "{\"conversationId\": \"c-001\", \"question\": \"자바 개발자 찾아줘\"}";

    @Autowired
    MockMvc mockMvc;

    @Autowired
    AccessTokenIssuer tokens;

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("ai.server-url", AI::url);
        registry.add("ai.chat.read-timeout", () -> "1s");
        registry.add("spring.neo4j.uri", () -> "bolt://localhost:1");
    }

    @BeforeEach
    void setUp() {
        AI.reset();
    }

    @Test
    void sendsTheQuestionWithServerDateTokenAndRole() throws Exception {
        AI.body = "{\"type\": \"notice\", \"reason\": \"OUT_OF_SCOPE\"}";
        String token = tokens.issue(new User(1L, "hr@sk.com", null, "인사담당", Role.HR, null));

        mockMvc.perform(post("/api/v1/chat").contentType(MediaType.APPLICATION_JSON)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token).content(QUESTION))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.type", is("notice")))
                .andExpect(jsonPath("$.reason", is("OUT_OF_SCOPE")))
                .andExpect(jsonPath("$.message").isNotEmpty());

        assertThat(AI.lastPath).isEqualTo("/api/v1/chat");
        assertThat(AI.lastUpgrade).isNull();
        assertThat(AI.lastAuthorization).isEqualTo("Bearer " + token);
        assertThat(sent("$.conversationId")).isEqualTo("c-001");
        assertThat(sent("$.question")).isEqualTo("자바 개발자 찾아줘");
        assertThat(sent("$.askedAt")).isEqualTo(LocalDate.now(ZoneId.of("Asia/Seoul")).toString());
        assertThat(sent("$.role")).isEqualTo("HR");
        assertThat(sent("$.history")).isEqualTo(List.of());
        assertThat(AI.lastBody).doesNotContain("pending", "option");
    }

    @Test
    void returnsClarifyAndSendsTheChosenOptionBack() throws Exception {
        AI.body = """
                {"type": "clarify", "about": "purpose", "question": "어떤 목적으로 찾으세요?",
                 "options": [{"label": "자바: 조건에 맞는 사람 찾기", "intent": "employee_search"},
                             {"label": "기타 (직접 입력)", "other": true}],
                 "resolved": [{"text": "자바", "field": "skillIds", "standardIds": ["S001"], "status": "linked"}],
                 "pending": {"intent": null, "filters": {"skillIds": ["S001"]}, "target": {},
                             "clarify": "purpose", "clarifyCount": 1}}""";

        chat(QUESTION).andExpect(status().isOk())
                .andExpect(jsonPath("$.type", is("clarify")))
                .andExpect(jsonPath("$.about", is("purpose")))
                .andExpect(jsonPath("$.options", hasSize(2)))
                .andExpect(jsonPath("$.options[1].other", is(true)))
                .andExpect(jsonPath("$.resolved[0].standardIds[0]", is("S001")))
                .andExpect(jsonPath("$.pending.clarifyCount", is(1)))
                .andExpect(jsonPath("$.pending").value(org.hamcrest.Matchers.hasKey("intent")));

        AI.body = "{\"type\": \"query\", \"intent\": \"employee_search\", \"filters\": {}, \"target\": {}}";
        chat("""
                {"conversationId": "c-001", "question": "자바: 조건에 맞는 사람 찾기",
                 "history": [{"role": "user", "text": "자바 잘하는 사람"},
                             {"role": "assistant", "text": "어떤 목적으로 찾으세요?", "query": {"intent": "employee_search"}}],
                 "pending": {"intent": null, "filters": {"skillIds": ["S001"]}, "clarify": "purpose", "clarifyCount": 1},
                 "option": {"label": "자바: 조건에 맞는 사람 찾기", "intent": "employee_search"}}""")
                // 이 테스트에는 Neo4j가 없다. 조회는 ChatSearchTests에서 확인한다.
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.code", is("GRAPH_UNAVAILABLE")));

        assertThat(sent("$.option.intent")).isEqualTo("employee_search");
        assertThat(sent("$.pending.filters.skillIds[0]")).isEqualTo("S001");
        assertThat(sent("$.pending.intent")).isNull();
        assertThat(AI.lastBody).contains("\"intent\":null");
        assertThat(sent("$.history[1].query.intent")).isEqualTo("employee_search");
    }

    @Test
    void mapsNoticeReasonsToCommonErrors() throws Exception {
        assertNotice("NOT_FOUND", 404, "CLIENT_RESOURCE_NOT_FOUND");
        assertNotice("INVALID_INPUT", 400, "CLIENT_VALIDATION_ERROR");
        assertNotice("TEMPORARY_ERROR", 503, "AI_UNAVAILABLE");
        assertNotice("SOMETHING_NEW", 503, "AI_UNAVAILABLE");
        AI.body = "{\"type\": \"notice\", \"reason\": \"TOO_MANY_CLARIFY\"}";
        chat(QUESTION).andExpect(status().isOk()).andExpect(jsonPath("$.reason", is("TOO_MANY_CLARIFY")));
    }

    @Test
    void passesThroughAgentAnswerWithoutReSearchingNeo4j() throws Exception {
        AI.body = """
                {"type": "answer",
                 "status": "OK",
                 "message": "조건에 맞는 1명을 찾았어요. 자격증 조건은 반영하지 못했어요.",
                 "query": {"intent": "employee_search", "branch": "find_people", "filters": {"skillIds": ["S001"]}, "limit": 10},
                 "resolved": [{"text": "자바", "field": "skillIds", "standardIds": ["S001"], "status": "linked"}],
                 "results": [{"employeeId": "V001", "name": "김개발", "careerYears": 7.5, "availableFrom": "2026-12"}],
                 "graph": {"nodes": [{"id": "EMPLOYEE:V001", "type": "EMPLOYEE", "label": "김개발", "properties": {}}],
                           "edges": [{"type": "WORKED_WITH", "source": "EMPLOYEE:V001", "target": "EMPLOYEE:V002"}]},
                 "compare": {"status": "OK", "basis": "SKILLSET", "target": {"id": "V001", "years": 5.0, "level": 3}},
                 "distribution": null,
                 "names": {"S001": "Java"},
                 "score": {"conditions": [{"key": "c0", "label": "Java"}], "axes": [{"key": "c0", "label": "Java"}], "ranked": [{"employeeId": "V001", "rank": 1}]},
                 "unapplied": [{"field": "certificationIds", "reason": "UNSUPPORTED"}],
                 "evidence": [{"employeeId": "V001", "markdown": "# 경력", "profileStatus": "available", "nodes": ["PROJECT:P0001"]}],
                 "agent": {"steps": [{"tool": "search_people", "status": "ok"}], "repairs": 0}}""";

        // Neo4j는 bolt://localhost:1로 내려가 있으므로 재검색을 시도하면 503이 난다.
        chat(QUESTION).andExpect(status().isOk())
                .andExpect(jsonPath("$.type", is("answer")))
                .andExpect(jsonPath("$.status", is("OK")))
                .andExpect(jsonPath("$.message", is("조건에 맞는 1명을 찾았어요. 자격증 조건은 반영하지 못했어요.")))
                .andExpect(jsonPath("$.query.intent", is("employee_search")))
                .andExpect(jsonPath("$.query.branch", is("find_people")))
                .andExpect(jsonPath("$.resolved[0].standardIds[0]", is("S001")))
                .andExpect(jsonPath("$.results[0].employeeId", is("V001")))
                .andExpect(jsonPath("$.results[0].availableFrom", is("2026-12")))
                .andExpect(jsonPath("$.graph.nodes[0].id", is("EMPLOYEE:V001")))
                .andExpect(jsonPath("$.graph.edges[0].id", is("EMPLOYEE:V001-WORKED_WITH-EMPLOYEE:V002")))
                .andExpect(jsonPath("$.compare.status", is("OK")))
                .andExpect(jsonPath("$.distribution").doesNotExist())
                .andExpect(jsonPath("$.names.S001", is("Java")))
                .andExpect(jsonPath("$.score.ranked[0].rank", is(1)))
                .andExpect(jsonPath("$.unapplied[0].field", is("certificationIds")))
                .andExpect(jsonPath("$.evidence[0].profileStatus", is("available")))
                .andExpect(jsonPath("$.evidence[0].nodes[0]", is("PROJECT:P0001")))
                .andExpect(jsonPath("$.agent.repairs", is(0)));

        // graph가 생략된 answer에서 Neo4j가 내려가 있어도 503 대신 빈 그래프로 답변을 유지한다.
        AI.body = """
                {"type": "answer",
                 "status": "OK",
                 "message": "1명을 찾았어요.",
                 "results": [{"employeeId": "V001", "name": "김개발"}]}""";

        chat(QUESTION).andExpect(status().isOk())
                .andExpect(jsonPath("$.type", is("answer")))
                .andExpect(jsonPath("$.results[0].employeeId", is("V001")))
                .andExpect(jsonPath("$.graph.nodes", hasSize(0)))
                .andExpect(jsonPath("$.graph.edges", hasSize(0)));

        AI.body = """
                {"type": "answer",
                 "status": "NO_TEAM",
                 "message": "로그인한 계정에 연결된 팀이 없어 팀원 안에서 찾을 수 없어요.",
                 "results": []}""";

        chat(QUESTION).andExpect(status().isOk())
                .andExpect(jsonPath("$.type", is("answer")))
                .andExpect(jsonPath("$.status", is("NO_TEAM")))
                .andExpect(jsonPath("$.message", is("로그인한 계정에 연결된 팀이 없어 팀원 안에서 찾을 수 없어요.")))
                .andExpect(jsonPath("$.results", hasSize(0)))
                .andExpect(jsonPath("$.graph.nodes", hasSize(0)))
                .andExpect(jsonPath("$.graph.edges", hasSize(0)));
    }

    @Test
    void returns503WhenAiFails() throws Exception {
        for (String body : List.of("not json", "[]", "{}", "{\"type\": \"unknown\"}",
                "{\"type\": \"answer\", \"status\": \"UNKNOWN\"}",
                "{\"type\": \"answer\", \"status\": 123}",
                "{\"type\": \"query\"}",
                "{\"type\": \"query\", \"intent\": \"something_new\", \"filters\": {}}",
                "{\"type\": \"query\", \"intent\": \"employee_search\", \"filters\": {\"skillIds\": \"S001\"}}",
                "{\"type\": \"query\", \"intent\": \"employee_search\", \"filters\": {\"period\": {\"from\": \"2026-05\", \"to\": \"2026-01\"}}}")) {
            AI.body = body;
            assertError(chat(QUESTION), 503, "AI_UNAVAILABLE");
        }
        AI.body = "{}";
        AI.status = 500;
        assertError(chat(QUESTION), 503, "AI_UNAVAILABLE");
        AI.status = 400;
        assertError(chat(QUESTION), 400, "CLIENT_VALIDATION_ERROR");
        AI.status = 200;
        AI.delayMillis = 2000;
        assertError(chat(QUESTION), 503, "AI_UNAVAILABLE");
    }

    @Test
    void rejectsInvalidRequestsWithoutCallingAi() throws Exception {
        String tooLong = "가".repeat(501);
        for (String body : List.of(
                "{", "{}",
                "{\"conversationId\": \"c\"}",
                "{\"question\": \"자바\"}",
                "{\"conversationId\": \"c\", \"question\": \" \"}",
                "{\"conversationId\": \"c\", \"question\": \"" + tooLong + "\"}",
                "{\"conversationId\": \"a\\nb\", \"question\": \"자바\"}",
                "{\"conversationId\": \"c\", \"question\": \"자바\", \"history\": [null]}",
                "{\"conversationId\": \"c\", \"question\": \"자바\", \"history\": [{\"role\": \"system\", \"text\": \"x\"}]}")) {
            assertError(chat(body), 400, "CLIENT_VALIDATION_ERROR");
        }
        assertThat(AI.calls).isZero();
    }

    @Test
    void requiresLogin() throws Exception {
        mockMvc.perform(post("/api/v1/chat").contentType(MediaType.APPLICATION_JSON).content(QUESTION))
                .andExpect(status().isUnauthorized());
        assertThat(AI.calls).isZero();
    }

    private void assertNotice(String reason, int status, String code) throws Exception {
        AI.body = "{\"type\": \"notice\", \"reason\": \"" + reason + "\"}";
        assertError(chat(QUESTION), status, code);
    }

    private static void assertError(ResultActions result, int status, String code) throws Exception {
        result.andExpect(status().is(status))
                .andExpect(jsonPath("$.code", is(code)))
                .andExpect(jsonPath("$.detail").isNotEmpty());
    }

    private ResultActions chat(String body) throws Exception {
        String token = tokens.issue(new User(1L, "test@sk.com", null, "테스트", Role.PM, null));
        return mockMvc.perform(post("/api/v1/chat").contentType(MediaType.APPLICATION_JSON)
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + token).content(body));
    }

    private static Object sent(String path) {
        return JsonPath.read(AI.lastBody, path);
    }
}
