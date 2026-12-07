package com.jevra.server.repository;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import org.neo4j.driver.exceptions.ServiceUnavailableException;
import org.neo4j.driver.exceptions.SessionExpiredException;
import org.springframework.core.io.ClassPathResource;
import org.springframework.data.neo4j.core.Neo4jClient;
import org.springframework.stereotype.Repository;

@Repository
public class GraphSearchRepository {
    public enum Query {
        EMPLOYEE_SEARCH("employee-search.cypher"),
        EMPLOYEE_DETAIL("employee-detail.cypher"),
        PROJECT_REVIEW("project-review.cypher"),
        PROJECT_RECOMMENDATION("project-recommendation.cypher"),
        CANDIDATE_EVIDENCE("candidate-evidence.cypher"),
        GROWTH_CHECK_TARGET("growth-check-target.cypher"),
        GROWTH_CHECK_HOLDERS("growth-check-holders.cypher"),
        SKILL_DISTRIBUTION("skill-distribution.cypher"),
        GRAPH_SEARCH_NODES("graph-search-nodes.cypher"),
        GRAPH_BROWSE("graph-browse.cypher"),
        GRAPH_OVERVIEW("graph-overview.cypher"),
        GRAPH_NODE("graph-node.cypher"),
        GRAPH_NODE_DETAIL("graph-node-detail.cypher"),
        GRAPH_NODE_NEIGHBORS("graph-node-neighbors.cypher");

        private final String filename;

        Query(String filename) {
            this.filename = filename;
        }
    }

    private final Neo4jClient neo4j;
    private final Map<Query, String> templates = new EnumMap<>(Query.class);

    public GraphSearchRepository(Neo4jClient neo4j) {
        this.neo4j = neo4j;
        for (Query query : Query.values()) {
            var resource = new ClassPathResource("cypher/" + query.filename);
            try (var input = resource.getInputStream()) {
                templates.put(query, new String(input.readAllBytes(), StandardCharsets.UTF_8));
            } catch (IOException e) {
                throw new UncheckedIOException("Unable to load Cypher template " + query.filename, e);
            }
        }
    }

    public List<Map<String, Object>> execute(Query query, Map<String, Object> parameters) {
        try {
            return List.copyOf(neo4j.query(templates.get(query)).bindAll(parameters).fetch().all());
        } catch (RuntimeException e) {
            if (isUnavailable(e)) {
                throw new GraphUnavailableException(e);
            }
            throw e;
        }
    }

    private static boolean isUnavailable(Throwable error) {
        for (Throwable cause = error; cause != null; cause = cause.getCause()) {
            if (cause instanceof ServiceUnavailableException || cause instanceof SessionExpiredException) {
                return true;
            }
        }
        return false;
    }
}
