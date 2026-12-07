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
    void returns503WhenAiFails() throws Exception {
        for (String body : List.of("not json", "[]", "{}", "{\"type\": \"unknown\"}",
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
