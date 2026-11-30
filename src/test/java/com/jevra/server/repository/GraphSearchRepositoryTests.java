package com.jevra.server.repository;

import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.jevra.server.repository.GraphSearchRepository.Query;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.neo4j.driver.AuthTokens;
import org.neo4j.driver.Config;
import org.neo4j.driver.GraphDatabase;
import org.springframework.data.neo4j.core.Neo4jClient;
import org.springframework.web.server.ResponseStatusException;

class GraphSearchRepositoryTests {
    @Test
    void returns503WhenNeo4jIsUnreachable() {
        var config = Config.builder().withConnectionTimeout(2, TimeUnit.SECONDS).build();
        try (var driver = GraphDatabase.driver("bolt://localhost:1", AuthTokens.none(), config)) {
            var repository = new GraphSearchRepository(Neo4jClient.create(driver));

            assertThatThrownBy(() -> repository.execute(Query.GRAPH_NODE_DETAIL, Map.of("nodeId", "V001")))
                    .isInstanceOf(ResponseStatusException.class)
                    .hasMessageContaining("503");
        }
    }
}
