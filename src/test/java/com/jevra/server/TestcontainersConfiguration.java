package com.jevra.server;

import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.test.context.DynamicPropertyRegistrar;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

/**
 * 통합 테스트용 공유 PostgreSQL(18 + pgvector) Testcontainers 설정.
 *
 * <p>컨텍스트마다 컨테이너를 새로 띄우지 않고 테스트 JVM당 1개를 지연 기동해 공유한다.
 * 컨테이너를 {@code @Bean}으로 직접 노출하면 {@code destroyMethod = ""}여도 Spring Boot가
 * {@code @DirtiesContext} 종료 시 {@code Startable.stop()}을 호출해 재기동 포트가 바뀌므로,
 * {@link DynamicPropertyRegistrar}로 접속 정보만 주입하고 종료 정리는 Ryuk에 맡긴다.
 */
@TestConfiguration(proxyBeanMethods = false)
public class TestcontainersConfiguration {

    private static final DockerImageName PGVECTOR_PG18 =
            DockerImageName.parse("pgvector/pgvector:pg18").asCompatibleSubstituteFor("postgres");

    private static final class Holder {
        static final PostgreSQLContainer INSTANCE = new PostgreSQLContainer(PGVECTOR_PG18);

        static {
            INSTANCE.start();
        }
    }

    @Bean
    DynamicPropertyRegistrar postgresProperties() {
        PostgreSQLContainer pg = Holder.INSTANCE;
        return registry -> {
            registry.add("spring.datasource.url", pg::getJdbcUrl);
            registry.add("spring.datasource.username", pg::getUsername);
            registry.add("spring.datasource.password", pg::getPassword);
        };
    }
}
