package com.jevra.server.chat;

import com.jevra.server.ai.AiChatClient;
import com.jevra.server.ai.AiUnavailableException;
import com.jevra.server.ai.dto.AiChatRequest;
import com.jevra.server.chat.dto.ChatRequest;
import com.jevra.server.chat.dto.ChatResponse;
import com.jevra.server.dto.GraphData;
import com.jevra.server.dto.GraphSearchResponse;
import com.jevra.server.service.Viewer;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

/** 앱의 질문을 AI에 보내 해석하고, 결과 종류에 따라 앱에 돌려준다. */
@Service
public class ChatService {
    private static final Logger log = LoggerFactory.getLogger(ChatService.class);
    private static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");

    private final AiChatClient ai;
    private final ChatQueryHandler queryHandler;

    public ChatService(AiChatClient ai, ChatQueryHandler queryHandler) {
        this.ai = ai;
        this.queryHandler = queryHandler;
    }

    /** @param viewer 로그인 사용자. 조회 범위(단기 지원의 팀원 등)를 정한다. */
    public ChatResponse chat(ChatRequest request, Viewer viewer) {
        return chat(request, viewer, null);
    }

    /**
     * @param viewer      로그인 사용자. 조회 범위와 AI에 전달할 role을 정한다.
     * @param accessToken 요청자의 raw JWT Access 토큰. AI가 BE API를 사용자 권한으로 호출할 때 사용한다.
     */
    public ChatResponse chat(ChatRequest request, Viewer viewer, String accessToken) {
        LocalDate askedAt = LocalDate.now(SEOUL);
        String role = viewer != null && viewer.role() != null ? viewer.role().name() : null;
        Map<String, Object> response;
        try {
            response = ai.chat(new AiChatRequest(request.conversationId(), askedAt, request.question(),
                    history(request), request.pending(), request.option(), role), accessToken);
        } catch (AiUnavailableException e) {
            log.warn("AI chat failed: conversationId={}", request.conversationId(), e);
            throw ChatException.aiUnavailable(e);
        }
        return switch (String.valueOf(response.get("type"))) {
            case "answer" -> answer(response, request.conversationId());
            case "query" -> queryHandler.handle(request.question(), askedAt, response, viewer);
            case "clarify" -> clarify(response);
            case "notice" -> notice(String.valueOf(response.get("reason")), request.conversationId());
            default -> {
                log.warn("AI chat returned an unknown type: conversationId={}", request.conversationId());
                throw ChatException.aiUnavailable(null);
            }
        };
    }

    private static List<AiChatRequest.Turn> history(ChatRequest request) {
        if (request.history() == null) {
            return List.of();
        }
        return request.history().stream()
                .map(turn -> new AiChatRequest.Turn(turn.role(), turn.text(), turn.query())).toList();
    }

    /**
     * AI 에이전트가 검색·평가·비교까지 완료해 돌려준 answer 응답을 재검색 없이 그대로 중계한다.
     * AI가 {@code graph}를 생략(또는 빈 그래프)하면 {@code results}의 정렬된 ID(최대 10개)로 기존 {@code graph(results)}를 채운다.
     */
    private ChatResponse.Answer answer(Map<String, Object> response, String conversationId) {
        GraphSearchResponse.Status status = parseStatus(response.get("status"), conversationId);
        List<Map<String, Object>> results = objects(response.get("results"));
        Map<String, Object> compare = object(response.get("compare"));
        Map<String, Object> distribution = object(response.get("distribution"));
        GraphData graph = resolveGraph(response.get("graph"), status, results, compare, distribution, conversationId);
        return new ChatResponse.Answer(
                "answer",
                status,
                text(response.get("message")),
                object(response.get("query")),
                objects(response.get("resolved")),
                results,
                graph,
                compare,
                distribution,
                stringMap(response.get("names")),
                object(response.get("score")),
                nullableObjects(response.get("unapplied")),
                nullableObjects(response.get("evidence")),
                object(response.get("agent"))
        );
    }

    private GraphData resolveGraph(
            Object rawGraph,
            GraphSearchResponse.Status status,
            List<Map<String, Object>> results,
            Map<String, Object> compare,
            Map<String, Object> distribution,
            String conversationId
    ) {
        if (rawGraph instanceof Map<?, ?> map) {
            GraphData parsed = parseGraph(map);
            if (!parsed.nodes().isEmpty() || !parsed.edges().isEmpty()) {
                return parsed;
            }
        }
        if (status != GraphSearchResponse.Status.OK || results.isEmpty() || compare != null || distribution != null) {
            return GraphData.EMPTY;
        }
        return queryHandler.graphOrEmpty(results, conversationId);
    }

    private static GraphSearchResponse.Status parseStatus(Object value, String conversationId) {
        if (value == null) {
            return GraphSearchResponse.Status.OK;
        }
        if (value instanceof String raw) {
            return switch (raw) {
                case "OK" -> GraphSearchResponse.Status.OK;
                case "PLANNED" -> GraphSearchResponse.Status.PLANNED;
                case "NO_TEAM" -> GraphSearchResponse.Status.NO_TEAM;
                default -> {
                    log.warn("AI chat answer returned an unknown status: conversationId={}, status={}",
                            conversationId, raw);
                    throw ChatException.aiUnavailable(null);
                }
            };
        }
        log.warn("AI chat answer returned a non-string status: conversationId={}", conversationId);
        throw ChatException.aiUnavailable(null);
    }

    private static GraphData parseGraph(Map<?, ?> map) {
        List<GraphData.Node> nodes = map.get("nodes") instanceof List<?> list
                ? list.stream().map(GraphData.Node::from).filter(Objects::nonNull).toList()
                : List.of();
        List<GraphData.Edge> edges = map.get("edges") instanceof List<?> list
                ? list.stream().map(ChatService::edge).filter(Objects::nonNull).toList()
                : List.of();
        return new GraphData(nodes, edges);
    }

    private static GraphData.Edge edge(Object value) {
        if (!(value instanceof Map<?, ?> data)
                || !(data.get("type") instanceof String type)
                || !(data.get("source") instanceof String source)
                || !(data.get("target") instanceof String target)) {
            return null;
        }
        String id = data.get("id") instanceof String existing ? existing : source + "-" + type + "-" + target;
        return new GraphData.Edge(id, type, source, target);
    }

    private static ChatResponse clarify(Map<String, Object> response) {
        return new ChatResponse.Clarify("clarify", text(response.get("about")), text(response.get("question")),
                objects(response.get("options")), objects(response.get("resolved")), object(response.get("pending")));
    }

    private static ChatResponse notice(String reason, String conversationId) {
        return switch (reason) {
            case "OUT_OF_SCOPE" -> ChatResponse.Notice.of(reason, "인재·프로젝트 검색과 관련된 질문에만 답할 수 있어요.");
            case "TOO_MANY_CLARIFY" -> ChatResponse.Notice.of(reason, "질문을 이해하지 못했어요. 조건을 바꿔 다시 질문해 주세요.");
            case "INVALID_INPUT" -> throw ChatException.invalidInput();
            case "NOT_FOUND" -> throw ChatException.notFound();
            default -> {
                log.warn("AI chat notice: conversationId={}, reason={}", conversationId, reason);
                throw ChatException.aiUnavailable(null);
            }
        };
    }

    private static String text(Object value) {
        return value instanceof String text ? text : null;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> object(Object value) {
        return value instanceof Map<?, ?> map ? (Map<String, Object>) map : null;
    }

    private static List<Map<String, Object>> objects(Object value) {
        return value instanceof List<?> list
                ? list.stream().map(ChatService::object).filter(Objects::nonNull).toList() : List.of();
    }

    private static List<Map<String, Object>> nullableObjects(Object value) {
        return value instanceof List<?> list
                ? list.stream().map(ChatService::object).filter(Objects::nonNull).toList() : null;
    }

    private static Map<String, String> stringMap(Object value) {
        if (!(value instanceof Map<?, ?> map) || map.isEmpty()) {
            return Map.of();
        }
        var result = new LinkedHashMap<String, String>();
        map.forEach((k, v) -> {
            if (k instanceof String key && v instanceof String val) {
                result.put(key, val);
            }
        });
        return result;
    }
}
