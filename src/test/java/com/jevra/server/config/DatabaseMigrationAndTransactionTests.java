package com.jevra.server.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.jevra.server.TestcontainersConfiguration;
import java.util.List;
import java.util.UUID;
import javax.sql.DataSource;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.data.neo4j.core.Neo4jClient;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;

@SpringBootTest
@Import({TestcontainersConfiguration.class, DatabaseMigrationAndTransactionTests.TestTxConfig.class})
class DatabaseMigrationAndTransactionTests {

    @Autowired
    JdbcTemplate jdbcTemplate;

    @Autowired
    DataSource dataSource;

    @Autowired
    PlatformTransactionManager transactionManager;

    @Autowired
    Neo4jClient neo4jClient;

    @Autowired
    TransactionalProbe transactionalProbe;

    @Test
    void flyway_마이그레이션이_V1부터_V3까지_적용되고_pgvector_PG18에서_동작한다() {
        List<String> versions = jdbcTemplate.queryForList(
                "SELECT version FROM flyway_schema_history WHERE success = true ORDER BY installed_rank",
                String.class
        );
        assertThat(versions).startsWith("1", "2", "3");

        assertV1ToV3SchemaPresent("public");

        Integer serverVersionNum = jdbcTemplate.queryForObject("SHOW server_version_num", Integer.class);
        assertThat(serverVersionNum).isGreaterThanOrEqualTo(180000);

        Integer pgvectorAvailable = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM pg_available_extensions WHERE name = 'vector'",
                Integer.class
        );
        assertThat(pgvectorAvailable).isEqualTo(1);
    }

    @Test
    void 기본_트랜잭션_매니저는_JDBC용이고_Neo4jClient도_함께_등록된다() {
        assertThat(transactionManager).isInstanceOf(DataSourceTransactionManager.class);
        assertThat(neo4jClient).isNotNull();
    }

    @Test
    void Transactional_어노테이션이_PostgreSQL_트랜잭션으로_롤백된다() {
        String email = "tx-rollback-" + UUID.randomUUID() + "@example.com";

        assertThatThrownBy(() -> transactionalProbe.insertUserAndFail(email))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("rollback-check");

        Integer count = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM users WHERE email = ?",
                Integer.class,
                email
        );
        assertThat(count).isZero();
    }

    @Test
    void 기존_RDS_테이블이_있는_스키마에서도_baseline과_후속_마이그레이션이_안전하게_적용된다() {
        // 1) PR #50 이전 상태(V1 3개 테이블 존재, users.google_id 없음) 시뮬레이션
        String legacySchema = "rds_legacy_test";
        jdbcTemplate.execute("DROP SCHEMA IF EXISTS " + legacySchema + " CASCADE");
        jdbcTemplate.execute("CREATE SCHEMA " + legacySchema);
        createLegacyV1Tables(legacySchema, false);

        try {
            Flyway.configure()
                    .dataSource(dataSource)
                    .schemas(legacySchema)
                    .baselineOnMigrate(true)
                    .baselineVersion("1")
                    .locations("classpath:db/migration")
                    .load()
                    .migrate();

            List<String> versions = jdbcTemplate.queryForList(
                    "SELECT version FROM " + legacySchema + ".flyway_schema_history WHERE success = true ORDER BY installed_rank",
                    String.class
            );
            assertThat(versions).startsWith("1", "2", "3");
            assertV1ToV3SchemaPresent(legacySchema);
        } finally {
            jdbcTemplate.execute("DROP SCHEMA IF EXISTS " + legacySchema + " CASCADE");
        }

        // 2) PR #50 이후 상태(V1 3개 테이블 + users.google_id와 유니크 인덱스 이미 존재) 시뮬레이션
        String postPr50Schema = "rds_post_pr50_test";
        jdbcTemplate.execute("DROP SCHEMA IF EXISTS " + postPr50Schema + " CASCADE");
        jdbcTemplate.execute("CREATE SCHEMA " + postPr50Schema);
        createLegacyV1Tables(postPr50Schema, true);

        try {
            Flyway.configure()
                    .dataSource(dataSource)
                    .schemas(postPr50Schema)
                    .baselineOnMigrate(true)
                    .baselineVersion("1")
                    .locations("classpath:db/migration")
                    .load()
                    .migrate();

            List<String> versions = jdbcTemplate.queryForList(
                    "SELECT version FROM " + postPr50Schema + ".flyway_schema_history WHERE success = true ORDER BY installed_rank",
                    String.class
            );
            assertThat(versions).startsWith("1", "2", "3");
            assertV1ToV3SchemaPresent(postPr50Schema);
        } finally {
            jdbcTemplate.execute("DROP SCHEMA IF EXISTS " + postPr50Schema + " CASCADE");
        }
    }

    private void createLegacyV1Tables(String schema, boolean includeGoogleId) {
        jdbcTemplate.execute("""
                CREATE TABLE %s.users (
                    id            BIGINT GENERATED BY DEFAULT AS IDENTITY PRIMARY KEY,
                    email         VARCHAR(255) NOT NULL UNIQUE,
                    password_hash VARCHAR(100),
                    name          VARCHAR(100) NOT NULL,
                    role          VARCHAR(20)  NOT NULL,
                    created_at    TIMESTAMP    NOT NULL DEFAULT CURRENT_TIMESTAMP
                )
                """.formatted(schema));
        jdbcTemplate.execute("""
                CREATE TABLE %s.refresh_tokens (
                    id         BIGINT GENERATED BY DEFAULT AS IDENTITY PRIMARY KEY,
                    user_id    BIGINT      NOT NULL REFERENCES %s.users (id) ON DELETE CASCADE,
                    token_hash VARCHAR(64) NOT NULL UNIQUE,
                    expires_at TIMESTAMP   NOT NULL,
                    revoked    BOOLEAN     NOT NULL DEFAULT FALSE,
                    created_at TIMESTAMP   NOT NULL DEFAULT CURRENT_TIMESTAMP
                )
                """.formatted(schema, schema));
        jdbcTemplate.execute("CREATE INDEX idx_refresh_tokens_user_id ON " + schema + ".refresh_tokens (user_id)");
        jdbcTemplate.execute("""
                CREATE TABLE %s.email_verifications (
                    email       VARCHAR(255) PRIMARY KEY,
                    code_hash   VARCHAR(64)  NOT NULL,
                    expires_at  TIMESTAMP    NOT NULL,
                    attempts    INT          NOT NULL DEFAULT 0,
                    verified_at TIMESTAMP,
                    sent_at     TIMESTAMP    NOT NULL
                )
                """.formatted(schema));
        if (includeGoogleId) {
            jdbcTemplate.execute("ALTER TABLE " + schema + ".users ADD COLUMN google_id VARCHAR(255)");
            jdbcTemplate.execute("CREATE UNIQUE INDEX uq_users_google_id ON " + schema + ".users (google_id)");
        }
    }

    private void assertV1ToV3SchemaPresent(String schema) {
        List<String> tables = jdbcTemplate.queryForList(
                """
                SELECT table_name
                FROM information_schema.tables
                WHERE table_schema = ? AND table_type = 'BASE TABLE'
                """,
                String.class,
                schema
        );
        assertThat(tables).contains("users", "refresh_tokens", "email_verifications");

        Integer googleIdColumns = jdbcTemplate.queryForObject(
                """
                SELECT COUNT(*)
                FROM information_schema.columns
                WHERE table_schema = ? AND table_name = 'users' AND column_name = 'google_id'
                """,
                Integer.class,
                schema
        );
        assertThat(googleIdColumns).isEqualTo(1);

        Integer googleIdIndexes = jdbcTemplate.queryForObject(
                """
                SELECT COUNT(*)
                FROM pg_indexes
                WHERE schemaname = ? AND tablename = 'users' AND indexname = 'uq_users_google_id'
                """,
                Integer.class,
                schema
        );
        assertThat(googleIdIndexes).isEqualTo(1);

        Integer employeeIdColumns = jdbcTemplate.queryForObject(
                """
                SELECT COUNT(*)
                FROM information_schema.columns
                WHERE table_schema = ? AND table_name = 'users' AND column_name = 'employee_id'
                """,
                Integer.class,
                schema
        );
        assertThat(employeeIdColumns).isEqualTo(1);

        Integer employeeIdIndexes = jdbcTemplate.queryForObject(
                """
                SELECT COUNT(*)
                FROM pg_indexes
                WHERE schemaname = ? AND tablename = 'users' AND indexname = 'uq_users_employee_id'
                """,
                Integer.class,
                schema
        );
        assertThat(employeeIdIndexes).isEqualTo(1);
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class TestTxConfig {

        @Bean
        TransactionalProbe transactionalProbe(JdbcTemplate jdbcTemplate) {
            return new TransactionalProbe(jdbcTemplate);
        }
    }

    static class TransactionalProbe {

        private final JdbcTemplate jdbcTemplate;

        TransactionalProbe(JdbcTemplate jdbcTemplate) {
            this.jdbcTemplate = jdbcTemplate;
        }

        @Transactional
        void insertUserAndFail(String email) {
            jdbcTemplate.update(
                    "INSERT INTO users (email, password_hash, name, role) VALUES (?, ?, ?, ?)",
                    email, "hash", "테스터", "PM"
            );
            throw new IllegalStateException("rollback-check");
        }
    }
}
