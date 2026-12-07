package com.jevra.server;

import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.test.context.DynamicPropertyRegistrar;
import org.testcontainers.neo4j.Neo4jContainer;
import org.testcontainers.utility.DockerImageName;

/**
 * 통합 테스트용 공유 Neo4j(5.26.32) Testcontainers 설정.
 *
 * <p>{@link TestcontainersConfiguration}의 중첩 클래스로 두면 Spring이 자동 등록해
 * Neo4j가 없어야 하는 테스트({@code ChatApiTests} 등)에도 주입되므로 별도 클래스로 분리한다.
 */
@TestConfiguration(proxyBeanMethods = false)
public class Neo4jTestcontainersConfiguration {

    private static final DockerImageName NEO4J_5 = DockerImageName.parse("neo4j:5.26.32");

    private static final class Holder {
        static final Neo4jContainer INSTANCE = new Neo4jContainer(NEO4J_5);

        static {
            INSTANCE.start();
        }
    }

    public static Neo4jContainer container() {
        return Holder.INSTANCE;
    }

    @Bean
    DynamicPropertyRegistrar neo4jProperties() {
        Neo4jContainer neo4j = container();
        return registry -> {
            registry.add("spring.neo4j.uri", neo4j::getBoltUrl);
            registry.add("spring.neo4j.authentication.username", () -> "neo4j");
            registry.add("spring.neo4j.authentication.password", neo4j::getAdminPassword);
        };
    }
}
