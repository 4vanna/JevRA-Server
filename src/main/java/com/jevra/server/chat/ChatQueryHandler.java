package com.jevra.server.chat;

import com.jevra.server.ai.dto.AiRankRequest.Candidate;
import com.jevra.server.ai.dto.AiRankRequest.Project;
import com.jevra.server.ai.dto.AiRankResponse.Ranked;
import com.jevra.server.chat.dto.ChatResponse;
import com.jevra.server.dto.GraphData;
import com.jevra.server.dto.GraphSearchRequest;
import com.jevra.server.dto.GraphSearchResponse;
import com.jevra.server.repository.GraphUnavailableException;
import com.jevra.server.service.GraphSearchService;
import com.jevra.server.service.Viewer;
import com.jevra.server.standard.StandardNameResolver;
import jakarta.validation.Validator;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;

/** AI가 만든 검색 조건(query)으로 조회하고, 사람 목록이면 적합도 순으로 정렬한다. */
@Component
public class ChatQueryHandler {
    private static final Logger log = LoggerFactory.getLogger(ChatQueryHandler.class);

    private final GraphSearchService search;
    private final CandidateRanker ranker;
    private final StandardNameResolver nameResolver;
    private final JsonMapper mapper;
    private final Validator validator;

    public ChatQueryHandler(GraphSearchService search, CandidateRanker ranker,
                            StandardNameResolver nameResolver, JsonMapper mapper,
                            Validator validator) {
        this.search = search;
        this.ranker = ranker;
        this.nameResolver = nameResolver;
        this.mapper = mapper;
        this.validator = validator;
    }

    public ChatResponse handle(String question, LocalDate askedAt, Map<String, Object> query, Viewer viewer) {
        GraphSearchRequest request = request(query);
        GraphSearchResponse found = search(request, viewer);
        List<Map<String, Object>> sameNames = sameNames(request, found.results());
        if (sameNames.size() > 1) {
            return askWhichEmployee(query, request, sameNames);
        }
        List<Map<String, Object>> results = found.results();
        GraphData graph = found.graph();
        if (found.status() == GraphSearchResponse.Status.OK && CandidateRanker.ranks(request.intent())) {
            List<Map<String, Object>> ranked = rank(question, askedAt, query, results);
            if (!employeeIds(ranked).equals(employeeIds(results))) {
                // 그래프에는 앞의 10명만 보여주므로 바뀐 순서로 다시 고른다.
                graph = graph(ranked);
            }
            results = ranked;
        }
        Map<String, Object> queryConditions = conditions(query);
        List<Map<String, Object>> resolved = objects(query.get("resolved"));
        Map<String, String> names = nameResolver.resolveFrom(
                queryConditions, resolved, results, found.compare(), found.distribution());
        return new ChatResponse.Answer("answer", found.status(), found.message(), queryConditions,
                resolved, results, graph, found.compare(), found.distribution(), names);
    }

    /** AI 응답이 약속한 모양이 아니면 사용자 잘못이 아니므로 AI 오류로 알린다. */
    private GraphSearchRequest request(Map<String, Object> query) {
        GraphSearchRequest request;
        try {
            request = mapper.convertValue(query, GraphSearchRequest.class);
        } catch (JacksonException | IllegalArgumentException e) {
            log.warn("AI query cannot be read", e);
            throw ChatException.aiUnavailable(e);
        }
        var violations = validator.validate(request);
        if (!violations.isEmpty()) {
            log.warn("AI query is invalid: {}", violations.stream()
                    .map(violation -> violation.getPropertyPath() + " " + violation.getMessage()).toList());
            throw ChatException.aiUnavailable(null);
        }
        return request;
    }

    private GraphSearchResponse search(GraphSearchRequest request, Viewer viewer) {
        try {
            return search.search(request, viewer);
        } catch (GraphUnavailableException e) {
            throw graphUnavailable(e);
        } catch (ResponseStatusException e) {
            log.warn("AI query was rejected", e);
            throw ChatException.aiUnavailable(e);
        }
    }

    private GraphData graph(List<Map<String, Object>> results) {
        try {
            return search.graph(results);
        } catch (GraphUnavailableException e) {
            throw graphUnavailable(e);
        }
    }

    /** AI answer에 graph가 비어 있을 때 결과 순서(최대 10개)대로 그래프를 채운다. Neo4j 장애 시 빈 그래프로 폴백한다. */
    GraphData graphOrEmpty(List<Map<String, Object>> results, String conversationId) {
        try {
            return search.graph(results);
        } catch (GraphUnavailableException e) {
            log.warn("Neo4j is unavailable while building answer graph; returning empty graph: conversationId={}",
                    conversationId, e);
            return GraphData.EMPTY;
        }
    }

    private static ChatException graphUnavailable(GraphUnavailableException e) {
        log.warn("Neo4j is unavailable", e);
        return ChatException.graphUnavailable(e);
    }

    /** 직원 행만 본다. 역량 분포 막대({id, name, count})처럼 직원이 아닌 행은 이름이 같아도 되묻지 않는다. */
    private static List<Map<String, Object>> sameNames(GraphSearchRequest request, List<Map<String, Object>> results) {
        String name = request.target() == null ? null : request.target().employeeName();
        return name == null || name.isBlank() ? List.of()
                : results.stream()
                        .filter(row -> row.get("employeeId") != null && name.strip().equals(row.get("name")))
                        .toList();
    }

    /** 같은 이름이 여러 명이면 되묻는다. 고른 보기의 구성원 ID는 AI를 거쳐 target.employeeName으로 돌아온다. */
    private static ChatResponse askWhichEmployee(Map<String, Object> query, GraphSearchRequest request,
                                                 List<Map<String, Object>> employees) {
        var options = new ArrayList<Map<String, Object>>();
        for (var employee : employees) {
            options.add(Map.of("label", employee.get("name") + " (" + employee.get("employeeId") + ")",
                    "employeeName", employee.get("employeeId")));
        }
        options.add(Map.of("label", "기타 (직접 입력)", "other", true));
        var pending = conditions(query);
        var target = new LinkedHashMap<>(object(query.get("target")));
        target.remove("employeeName");
        pending.put("target", target);
        pending.put("clarify", "target");
        pending.put("clarifyCount", 1);
        return new ChatResponse.Clarify("clarify", "target",
                "\"" + request.target().employeeName().strip() + "\"은(는) 여러 명이에요. 누구를 말씀하시나요?",
                options, objects(query.get("resolved")), pending);
    }

    private List<Map<String, Object>> rank(String question, LocalDate askedAt, Map<String, Object> query,
                                           List<Map<String, Object>> employees) {
        var rows = new LinkedHashMap<Object, Map<String, Object>>();
        employees.forEach(employee -> rows.put(employee.get("employeeId"), employee));
        List<Candidate> candidates = rows.values().stream().map(ChatQueryHandler::candidate).toList();
        var ordered = new ArrayList<Map<String, Object>>();
        for (Ranked ranked : ranker.rank(question, askedAt, query, candidates)) {
            var row = new LinkedHashMap<>(rows.get(ranked.employeeId()));
            row.put("fitScore", ranked.fitScore());
            row.put("fitLabel", ranked.fitLabel());
            row.put("reasons", ranked.reasons() == null ? List.of() : ranked.reasons());
            row.put("unmet", ranked.unmet() == null ? List.of() : ranked.unmet());
            ordered.add(row);
        }
        return List.copyOf(ordered);
    }

    private static Candidate candidate(Map<String, Object> row) {
        return new Candidate(
                text(row.get("employeeId")),
                row.get("careerYears") instanceof Number years ? years.doubleValue() : null,
                text(row.get("availableFrom")),
                texts(row.get("jobIds")),
                texts(row.get("skillsetIds")),
                texts(row.get("memberSkillIds")),
                objects(row.get("projects")).stream().map(project -> new Project(text(project.get("projectId")),
                        texts(project.get("roleIds")), texts(project.get("skillIds")),
                        text(project.get("start")), text(project.get("end")))).toList());
    }

    /** 앱이 다음 질문의 history에 담아 보낼 검색 조건. */
    private static Map<String, Object> conditions(Map<String, Object> query) {
        var conditions = new LinkedHashMap<String, Object>();
        for (String key : List.of("intent", "filters", "target", "limit")) {
            if (query.get(key) != null) {
                conditions.put(key, query.get(key));
            }
        }
        return conditions;
    }

    private static List<Object> employeeIds(List<Map<String, Object>> rows) {
        return rows.stream().map(row -> row.get("employeeId")).toList();
    }

    private static String text(Object value) {
        return value instanceof String text ? text : null;
    }

    private static List<String> texts(Object value) {
        return value instanceof List<?> list
                ? list.stream().filter(String.class::isInstance).map(String.class::cast).toList() : List.of();
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> object(Object value) {
        return value instanceof Map<?, ?> map ? (Map<String, Object>) map : Map.of();
    }

    private static List<Map<String, Object>> objects(Object value) {
        return value instanceof List<?> list
                ? list.stream().filter(Map.class::isInstance).map(ChatQueryHandler::object).toList() : List.of();
    }
}
