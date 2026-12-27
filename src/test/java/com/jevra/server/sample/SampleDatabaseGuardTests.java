package com.jevra.server.sample;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.jevra.server.TestcontainersConfiguration;
import java.net.URI;
import javax.sql.DataSource;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;

@SpringBootTest
@Import(TestcontainersConfiguration.class)
class SampleDatabaseGuardTests {

    @Autowired
    DataSource dataSource;

    @Test
    void unmarkedPostgresIsRejectedBeforeFlywayCanWrite() {
        Flyway flyway = mock(Flyway.class);
        when(flyway.getConfiguration()).thenReturn(Flyway.configure().dataSource(dataSource));
        var guard = new SampleDatabaseGuard(URI.create("bolt://localhost:7687"), true, "");
        assertThatThrownBy(() -> guard.migrate(flyway)).isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("로컬 PostgreSQL");
        verify(flyway, never()).migrate();
    }

    @Test
    void onlyDirectLocalAndComposeGraphEndpointsAreEligible() {
        assertThat(SampleDatabaseGuard.isLocalGraph(URI.create("bolt://neo4j:7687"))).isTrue();
        assertThat(SampleDatabaseGuard.isLocalGraph(URI.create("bolt://[::1]:7687"))).isTrue();
        assertThat(SampleDatabaseGuard.isLocalGraph(URI.create("bolt://remote.example:7687"))).isFalse();
        assertThat(SampleDatabaseGuard.isLocalGraph(URI.create("neo4j://localhost:7687"))).isFalse();
    }
}
