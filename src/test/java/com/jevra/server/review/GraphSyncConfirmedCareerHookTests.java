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
        com.jevra.server.service.GraphBrowseService browseService = mock(com.jevra.server.service.GraphBrowseService.class);
        @SuppressWarnings("unchecked")
        ObjectProvider<GraphSyncService> provider = mock(ObjectProvider.class);
        @SuppressWarnings("unchecked")
        ObjectProvider<com.jevra.server.service.GraphBrowseService> browseProvider = mock(ObjectProvider.class);
        org.mockito.Mockito.doAnswer(inv -> {
            inv.<java.util.function.Consumer<com.jevra.server.service.GraphBrowseService>>getArgument(0)
                    .accept(browseService);
            return null;
        }).when(browseProvider).ifAvailable(any());
        JdbcClient jdbcClient = mockJdbcClientForUpdate();

        CareerGraph graph = new CareerGraph(
                new CareerGraph.Employee("EMP-1", "홍길동", 5.0),
                List.of(),
                List.of()
        );
        when(provider.getIfAvailable()).thenReturn(syncService);
        when(builder.buildForEmployee("EMP-1")).thenReturn(Optional.of(graph));

        GraphSyncConfirmedCareerHook hook = new GraphSyncConfirmedCareerHook(
                props, builder, provider, jdbcClient, browseProvider);
        hook.onCareerConfirmed(new ConfirmedCareerHook.ConfirmedCareerEvent("file-1", "EMP-1", "job-1", 2));

        verify(builder).buildForEmployee("EMP-1");
        verify(syncService).sync(eq(graph), any(LocalDate.class));
        verify(browseService).evictOverviewCache();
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
        @SuppressWarnings("unchecked")
        ObjectProvider<com.jevra.server.service.GraphBrowseService> browseProvider = mock(ObjectProvider.class);
        JdbcClient jdbcClient = mockJdbcClientForUpdate();

        CareerGraph graph = new CareerGraph(
                new CareerGraph.Employee("EMP-2", "김철수", 3.0),
                List.of(),
                List.of()
        );
        when(provider.getIfAvailable()).thenReturn(syncService);
        when(builder.buildForEmployee("EMP-2")).thenReturn(Optional.of(graph));
        doThrow(new RuntimeException("Neo4j down")).when(syncService).sync(eq(graph), any(LocalDate.class));

        GraphSyncConfirmedCareerHook hook = new GraphSyncConfirmedCareerHook(
                props, builder, provider, jdbcClient, browseProvider);

        assertThatCode(() -> hook.onCareerConfirmed(
                new ConfirmedCareerHook.ConfirmedCareerEvent("file-2", "EMP-2", "job-2", 1)))
                .doesNotThrowAnyException();
        verify(syncService).sync(eq(graph), any(LocalDate.class));
        verify(browseProvider, never()).ifAvailable(any());
        JdbcClient.StatementSpec stmt = jdbcClient.sql("");
        verify(stmt).params("RUNNING", null, "job-2");
        verify(stmt).params("FAILED", "Neo4j down", "job-2");
    }

    @Test
    void Neo4j_동기화_성공_후_PG_상태_업데이트가_실패해도_캐시는_무효화한다() {
        ConfirmedCareerGraphBuilder builder = mock(ConfirmedCareerGraphBuilder.class);
        GraphSyncService syncService = mock(GraphSyncService.class);
        com.jevra.server.service.GraphBrowseService browseService = mock(com.jevra.server.service.GraphBrowseService.class);
        @SuppressWarnings("unchecked")
        ObjectProvider<GraphSyncService> provider = mock(ObjectProvider.class);
        @SuppressWarnings("unchecked")
        ObjectProvider<com.jevra.server.service.GraphBrowseService> browseProvider = mock(ObjectProvider.class);
        org.mockito.Mockito.doAnswer(inv -> {
            inv.<java.util.function.Consumer<com.jevra.server.service.GraphBrowseService>>getArgument(0)
                    .accept(browseService);
            return null;
        }).when(browseProvider).ifAvailable(any());

        JdbcClient jdbcClient = mock(JdbcClient.class);
        JdbcClient.StatementSpec stmt = mock(JdbcClient.StatementSpec.class);
        when(jdbcClient.sql(any(String.class))).thenReturn(stmt);
        when(stmt.params(any(Object[].class))).thenReturn(stmt);
        // RUNNING -> 성공, SYNCED -> 타임아웃 실패, FAILED -> 성공
        when(stmt.update())
                .thenReturn(1)
                .thenThrow(new RuntimeException("Hikari connection timeout"))
                .thenReturn(1);

        CareerGraph graph = new CareerGraph(
                new CareerGraph.Employee("EMP-7", "이영희", 4.0),
                List.of(),
                List.of()
        );
        when(provider.getIfAvailable()).thenReturn(syncService);
        when(builder.buildForEmployee("EMP-7")).thenReturn(Optional.of(graph));

        GraphSyncConfirmedCareerHook hook = new GraphSyncConfirmedCareerHook(
                props(true), builder, provider, jdbcClient, browseProvider);

        assertThatCode(() -> hook.onCareerConfirmed(
                new ConfirmedCareerHook.ConfirmedCareerEvent("file-7", "EMP-7", "job-7", 3)))
                .doesNotThrowAnyException();
        verify(syncService).sync(eq(graph), any(LocalDate.class));
        verify(browseService).evictOverviewCache();
        verify(stmt).params("FAILED", "Hikari connection timeout", "job-7");
    }

    @Test
    void 그래프_동기화가_비활성화되어_있으면_호출하지_않고_FAILED와_사유를_기록한다() {
        ConfirmedCareerGraphBuilder builder = mock(ConfirmedCareerGraphBuilder.class);
        @SuppressWarnings("unchecked")
        ObjectProvider<GraphSyncService> provider = mock(ObjectProvider.class);
        JdbcClient jdbcClient = mockJdbcClientForUpdate();

        GraphSyncConfirmedCareerHook hook = new GraphSyncConfirmedCareerHook(props(false), builder, provider, jdbcClient);
        hook.onCareerConfirmed(new ConfirmedCareerHook.ConfirmedCareerEvent("file-3", "EMP-3", "job-3", 1));

        verify(builder, never()).buildForEmployee(any());
        verify(provider, never()).getIfAvailable();
        JdbcClient.StatementSpec stmt = jdbcClient.sql("");
        verify(stmt).params("FAILED", GraphSyncConfirmedCareerHook.DISABLED_MESSAGE, "job-3");
        verify(stmt, never()).params("RUNNING", null, "job-3");
    }

    @Test
    void GraphSyncService가_없으면_FAILED와_사유를_기록한다() {
        ConfirmedCareerGraphBuilder builder = mock(ConfirmedCareerGraphBuilder.class);
        @SuppressWarnings("unchecked")
        ObjectProvider<GraphSyncService> provider = mock(ObjectProvider.class);
        JdbcClient jdbcClient = mockJdbcClientForUpdate();
        when(provider.getIfAvailable()).thenReturn(null);

        GraphSyncConfirmedCareerHook hook = new GraphSyncConfirmedCareerHook(props(true), builder, provider, jdbcClient);
        hook.onCareerConfirmed(new ConfirmedCareerHook.ConfirmedCareerEvent("file-4", "EMP-4", "job-4", 1));

        verify(builder, never()).buildForEmployee(any());
        JdbcClient.StatementSpec stmt = jdbcClient.sql("");
        verify(stmt).params("FAILED", GraphSyncConfirmedCareerHook.UNAVAILABLE_MESSAGE, "job-4");
    }

    @Test
    void 그래프를_조립할_구성원이_없으면_FAILED와_사유를_기록한다() {
        ConfirmedCareerGraphBuilder builder = mock(ConfirmedCareerGraphBuilder.class);
        GraphSyncService syncService = mock(GraphSyncService.class);
        @SuppressWarnings("unchecked")
        ObjectProvider<GraphSyncService> provider = mock(ObjectProvider.class);
        JdbcClient jdbcClient = mockJdbcClientForUpdate();
        when(provider.getIfAvailable()).thenReturn(syncService);
        when(builder.buildForEmployee("EMP-5")).thenReturn(Optional.empty());

        GraphSyncConfirmedCareerHook hook = new GraphSyncConfirmedCareerHook(props(true), builder, provider, jdbcClient);
        hook.onCareerConfirmed(new ConfirmedCareerHook.ConfirmedCareerEvent("file-5", "EMP-5", "job-5", 1));

        verify(syncService, never()).sync(any(), any());
        JdbcClient.StatementSpec stmt = jdbcClient.sql("");
        verify(stmt).params("RUNNING", null, "job-5");
        verify(stmt).params("FAILED", GraphSyncConfirmedCareerHook.NO_EMPLOYEE_MESSAGE, "job-5");
    }

    @Test
    void 그래프_조립_중_예외가_나도_전파하지_않고_FAILED와_오류_메시지를_기록한다() {
        ConfirmedCareerGraphBuilder builder = mock(ConfirmedCareerGraphBuilder.class);
        GraphSyncService syncService = mock(GraphSyncService.class);
        @SuppressWarnings("unchecked")
        ObjectProvider<GraphSyncService> provider = mock(ObjectProvider.class);
        JdbcClient jdbcClient = mockJdbcClientForUpdate();
        when(provider.getIfAvailable()).thenReturn(syncService);
        when(builder.buildForEmployee("EMP-6")).thenThrow(new IllegalStateException("확정 경력 조회 실패"));

        GraphSyncConfirmedCareerHook hook = new GraphSyncConfirmedCareerHook(props(true), builder, provider, jdbcClient);

        assertThatCode(() -> hook.onCareerConfirmed(
                new ConfirmedCareerHook.ConfirmedCareerEvent("file-6", "EMP-6", "job-6", 1)))
                .doesNotThrowAnyException();
        verify(syncService, never()).sync(any(), any());
        JdbcClient.StatementSpec stmt = jdbcClient.sql("");
        verify(stmt).params("RUNNING", null, "job-6");
        verify(stmt).params("FAILED", "확정 경력 조회 실패", "job-6");
    }

    private static ReviewProperties props(boolean graphSyncEnabled) {
        return new ReviewProperties(
                new ReviewProperties.AiHrDecisions("mock", Duration.ofSeconds(2), Duration.ofSeconds(5)),
                new ReviewProperties.GraphSync(graphSyncEnabled)
        );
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
