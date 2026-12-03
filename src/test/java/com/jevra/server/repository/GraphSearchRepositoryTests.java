package com.jevra.server.repository;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.hamcrest.Matchers.is;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jevra.server.common.ApiExceptionHandler;
import com.jevra.server.controller.GraphBrowseController;
import com.jevra.server.profile.ProfileAccessScope;
import com.jevra.server.repository.GraphSearchRepository.Query;
import com.jevra.server.service.GraphBrowseService;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.neo4j.driver.AuthTokens;
import org.neo4j.driver.Config;
import org.neo4j.driver.Driver;
import org.neo4j.driver.GraphDatabase;
import org.springframework.data.neo4j.core.Neo4jClient;
import org.springframework.http.MediaType;
import org.springframework.security.web.method.annotation.AuthenticationPrincipalArgumentResolver;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

/** Neo4j에 연결할 수 없을 때. */
class GraphSearchRepositoryTests {
    private Driver driver;
    private GraphSearchRepository repository;

    @BeforeEach
    void setUp() {
        var config = Config.builder().withConnectionTimeout(2, TimeUnit.SECONDS).build();
        driver = GraphDatabase.driver("bolt://localhost:1", AuthTokens.none(), config);
        repository = new GraphSearchRepository(Neo4jClient.create(driver));
    }

    @AfterEach
    void tearDown() {
        driver.close();
    }

    @Test
    void throwsGraphUnavailable() {
        assertThatThrownBy(() -> repository.execute(Query.GRAPH_NODE_DETAIL, Map.of("nodeId", "V001")))
                .isInstanceOf(GraphUnavailableException.class);
    }

    @Test
    void apiReturns503Problem() throws Exception {
        var mockMvc = MockMvcBuilders.standaloneSetup(new GraphBrowseController(
                        new GraphBrowseService(repository), new ProfileAccessScope(null)))
                .setCustomArgumentResolvers(new AuthenticationPrincipalArgumentResolver())
                .setControllerAdvice(new ApiExceptionHandler())
                .build();

        for (String path : new String[] {"/api/v1/graph", "/api/v1/graph/overview",
                "/api/v1/graph/nodes/EMPLOYEE:V001", "/api/v1/graph/nodes/EMPLOYEE:V001/neighbors"}) {
            mockMvc.perform(get(path))
                    .andExpect(status().isServiceUnavailable())
                    .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                    .andExpect(jsonPath("$.status", is(503)))
                    .andExpect(jsonPath("$.detail", is("그래프 데이터베이스에 연결할 수 없습니다. 잠시 후 다시 시도해 주세요.")));
        }
    }
}
