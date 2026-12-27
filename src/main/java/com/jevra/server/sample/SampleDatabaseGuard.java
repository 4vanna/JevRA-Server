package com.jevra.server.sample;

import java.net.URI;
import java.util.Locale;
import java.util.Set;
import org.flywaydb.core.Flyway;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.flyway.autoconfigure.FlywayMigrationStrategy;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/** 샘플 실행에서는 Flyway와 기동 시 작업 복구보다 먼저 대상 DB를 확인한다. */
@Component
@Profile("sample-load")
class SampleDatabaseGuard implements FlywayMigrationStrategy {

    private final URI neo4jUri;

    SampleDatabaseGuard(@Value("${spring.neo4j.uri}") URI neo4jUri,
            @Value("${spring.flyway.enabled:true}") boolean flywayEnabled,
            @Value("${spring.flyway.url:}") String flywayUrl) {
        if (!flywayEnabled || !flywayUrl.isBlank()) {
            throw new IllegalStateException("sample-load는 앱과 같은 PostgreSQL에서 Flyway를 실행해야 합니다.");
        }
        this.neo4jUri = neo4jUri;
    }

    @Override
    public void migrate(Flyway flyway) {
        var db = JdbcClient.create(flyway.getConfiguration().getDataSource());
        if (!isLocalGraph(neo4jUri) || !db.sql("""
                SELECT current_setting('jevra.allow_sample_load', true) IS NOT DISTINCT FROM 'on'
                """).query(Boolean.class).single()) {
            throw new IllegalStateException("샘플은 compose.yaml의 샘플 적재가 허용된 로컬 PostgreSQL과 Neo4j에서만 실행할 수 있습니다.");
        }
        // 이전 버전 또는 빈 DB에서도 기존 데이터를 먼저 확인한 뒤에만 마이그레이션한다.
        if (hasTable(db, "users") && !db.sql("SELECT EXISTS (SELECT 1 FROM users WHERE email = ?)")
                .param(SampleDataLoader.HR_EMAIL).query(Boolean.class).single()) {
            boolean hasUsers = db.sql("SELECT EXISTS (SELECT 1 FROM users)").query(Boolean.class).single();
            if (hasUsers || (hasTable(db, "employee") && db.sql("SELECT EXISTS (SELECT 1 FROM employee)")
                    .query(Boolean.class).single())) {
                throw new IllegalStateException("기존 계정·직원이 있습니다. 최초 샘플 적재는 빈 로컬 DB에서 실행하세요.");
            }
        }
        if (hasTable(db, "profile_file") && db.sql("""
                SELECT EXISTS (SELECT 1 FROM profile_file f JOIN users u ON u.id = f.uploaded_by WHERE u.email <> ?)
                """).param(SampleDataLoader.HR_EMAIL).query(Boolean.class).single()) {
            throw new IllegalStateException("다른 사용자의 경력 파일이 있습니다. 샘플 전용 로컬 DB를 사용하세요.");
        }
        flyway.migrate();
    }

    private static boolean hasTable(JdbcClient db, String table) {
        return db.sql("SELECT to_regclass(?) IS NOT NULL").param(table).query(Boolean.class).single();
    }

    static boolean isLocalGraph(URI uri) {
        String host = uri.getHost();
        return "bolt".equalsIgnoreCase(uri.getScheme()) && host != null
                && Set.of("localhost", "127.0.0.1", "[::1]", "neo4j").contains(host.toLowerCase(Locale.ROOT));
    }
}
