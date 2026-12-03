package com.jevra.server.review;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.jevra.server.graph.CareerGraph;
import com.jevra.server.graph.GraphSyncService;
import java.time.Duration;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * {@link GraphSyncConfirmedCareerHook} 단위 검증 (#65 ↔ #56 연계 어댑터).
 */
class GraphSyncConfirmedCareerHookTests {

    @Test
    void 그래프_동기화_활성화시_CareerGraph를_조립해_GraphSyncService를_호출한다() {
        ReviewProperties props = new ReviewProperties(
                new ReviewProperties.AiHrDecisions("mock", Duration.ofSeconds(2), Duration.ofSeconds(5)),
                new ReviewProperties.GraphSync(true)
        );
        ConfirmedCareerGraphBuilder builder = mock(ConfirmedCareerGraphBuilder.class);
        GraphSyncService syncService = mock(GraphSyncService.class);
        @SuppressWarnings("unchecked")
        ObjectProvider<GraphSyncService> provider = mock(ObjectProvider.class);
        JdbcClient jdbcClient = mockJdbcClientForUpdate();

        CareerGraph graph = new CareerGraph(
                new CareerGraph.Employee("EMP-1", "홍길동", 5.0),
                List.of(),
                List.of()
        );
        when(provider.getIfAvailable()).thenReturn(syncService);
        when(builder.buildForEmployee("EMP-1")).thenReturn(Optional.of(graph));

        GraphSyncConfirmedCareerHook hook = new GraphSyncConfirmedCareerHook(props, builder, provider, jdbcClient);
        hook.onCareerConfirmed(new ConfirmedCareerHook.ConfirmedCareerEvent("file-1", "EMP-1", "job-1", 2));

        verify(builder).buildForEmployee("EMP-1");
        verify(syncService).sync(eq(graph), any(LocalDate.class));
        JdbcClient.StatementSpec stmt = jdbcClient.sql("");
        verify(stmt).params("RUNNING", null, "job-1");
        verify(stmt).params("SYNCED", 2, "job-1");
    }

    @Test
    void 그래프_동기화_실패시에도_예외를_전파하지_않고_PG_확정과_오류_메시지를_기록한다() {
        ReviewProperties props = new ReviewProperties(
                new ReviewProperties.AiHrDecisions("mock", Duration.ofSeconds(2), Duration.ofSeconds(5)),
                new ReviewProperties.GraphSync(true)
        );
        ConfirmedCareerGraphBuilder builder = mock(ConfirmedCareerGraphBuilder.class);
        GraphSyncService syncService = mock(GraphSyncService.class);
        @SuppressWarnings("unchecked")
        ObjectProvider<GraphSyncService> provider = mock(ObjectProvider.class);
        JdbcClient jdbcClient = mockJdbcClientForUpdate();

        CareerGraph graph = new CareerGraph(
                new CareerGraph.Employee("EMP-2", "김철수", 3.0),
                List.of(),
                List.of()
        );
        when(provider.getIfAvailable()).thenReturn(syncService);
        when(builder.buildForEmployee("EMP-2")).thenReturn(Optional.of(graph));
        doThrow(new RuntimeException("Neo4j down")).when(syncService).sync(eq(graph), any(LocalDate.class));

        GraphSyncConfirmedCareerHook hook = new GraphSyncConfirmedCareerHook(props, builder, provider, jdbcClient);

        assertThatCode(() -> hook.onCareerConfirmed(
                new ConfirmedCareerHook.ConfirmedCareerEvent("file-2", "EMP-2", "job-2", 1)))
                .doesNotThrowAnyException();
        verify(syncService).sync(eq(graph), any(LocalDate.class));
        JdbcClient.StatementSpec stmt = jdbcClient.sql("");
        verify(stmt).params("RUNNING", null, "job-2");
        verify(stmt).params("FAILED", "Neo4j down", "job-2");
    }

    @Test
    void 그래프_동기화가_비활성화되어_있으면_호출을_건너뛴다() {
        ReviewProperties props = new ReviewProperties(
                new ReviewProperties.AiHrDecisions("mock", Duration.ofSeconds(2), Duration.ofSeconds(5)),
                new ReviewProperties.GraphSync(false)
        );
        ConfirmedCareerGraphBuilder builder = mock(ConfirmedCareerGraphBuilder.class);
        @SuppressWarnings("unchecked")
        ObjectProvider<GraphSyncService> provider = mock(ObjectProvider.class);
        JdbcClient jdbcClient = mock(JdbcClient.class);

        GraphSyncConfirmedCareerHook hook = new GraphSyncConfirmedCareerHook(props, builder, provider, jdbcClient);
        hook.onCareerConfirmed(new ConfirmedCareerHook.ConfirmedCareerEvent("file-3", "EMP-3", "job-3", 1));

        verify(builder, never()).buildForEmployee(any());
        verify(provider, never()).getIfAvailable();
    }

    private static JdbcClient mockJdbcClientForUpdate() {
        JdbcClient jdbcClient = mock(JdbcClient.class);
        JdbcClient.StatementSpec stmt = mock(JdbcClient.StatementSpec.class);
        when(jdbcClient.sql(any(String.class))).thenReturn(stmt);
        when(stmt.params(any(Object[].class))).thenReturn(stmt);
        when(stmt.update()).thenReturn(1);
        return jdbcClient;
    }
}
