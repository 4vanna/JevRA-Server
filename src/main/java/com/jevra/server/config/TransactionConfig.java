package com.jevra.server.config;

import javax.sql.DataSource;
import org.neo4j.driver.Driver;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Primary;
import org.springframework.data.neo4j.core.transaction.Neo4jTransactionManager;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.PlatformTransactionManager;

/**
 * JDBC(PostgreSQL) 트랜잭션 매니저를 기본({@code @Primary})으로 등록한다.
 *
 * <p>{@code spring-boot-starter-data-neo4j} 의존성이 함께 있을 때
 * {@code @Transactional}이 Neo4j 대신 PostgreSQL 트랜잭션으로 동작하도록 한다.
 * Neo4j 쓰기는 {@link #NEO4J} 이름의 매니저를 지정해서 쓴다.
 */
@Configuration
public class TransactionConfig {

    public static final String NEO4J = "neo4jTransactionManager";

    @Bean
    @Primary
    public PlatformTransactionManager transactionManager(DataSource dataSource) {
        return new DataSourceTransactionManager(dataSource);
    }

    @Bean(NEO4J)
    public PlatformTransactionManager neo4jTransactionManager(Driver driver) {
        return new Neo4jTransactionManager(driver);
    }
}
