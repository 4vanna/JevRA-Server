package com.jevra.server.config;

import javax.sql.DataSource;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.PlatformTransactionManager;

/**
 * JDBC(PostgreSQL) 트랜잭션 매니저를 기본({@code @Primary})으로 등록한다.
 *
 * <p>{@code spring-boot-starter-data-neo4j} 의존성이 함께 있을 때
 * {@code @Transactional}이 Neo4j 대신 PostgreSQL 트랜잭션으로 동작하도록 한다.
 * Neo4j 쓰기 트랜잭션 매니저는 그래프 쓰기 작업 도입 시 별도 빈 이름으로 추가한다.
 */
@Configuration
public class TransactionConfig {

    @Bean
    @Primary
    public PlatformTransactionManager transactionManager(DataSource dataSource) {
        return new DataSourceTransactionManager(dataSource);
    }
}
