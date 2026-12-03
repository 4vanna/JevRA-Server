package com.jevra.server.review;

import com.jevra.server.graph.CareerGraph;
import com.jevra.server.graph.GraphSyncService;
import java.time.LocalDate;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/**
 * HR 확정 완료 후 #56 {@link GraphSyncService}를 조건부로 호출하는 {@link ConfirmedCareerHook} 기본 구현체.
 *
 * <p>{@code jevra.review.graph-sync.enabled=true}이고 {@link GraphSyncService} 빈이 존재할 때만
 * 확정 경력 테이블에서 {@link CareerGraph}를 조립해 Neo4j에 반영하고
 * {@code processing_job.graph_sync_status}를 {@code RUNNING → SYNCED/FAILED}로 기록한다.
 */
@Component
public class GraphSyncConfirmedCareerHook implements ConfirmedCareerHook {

    private static final Logger log = LoggerFactory.getLogger(GraphSyncConfirmedCareerHook.class);

    private final ReviewProperties properties;
    private final ConfirmedCareerGraphBuilder graphBuilder;
    private final ObjectProvider<GraphSyncService> graphSyncServiceProvider;
    private final JdbcClient jdbcClient;

    public GraphSyncConfirmedCareerHook(
            ReviewProperties properties,
            ConfirmedCareerGraphBuilder graphBuilder,
            ObjectProvider<GraphSyncService> graphSyncServiceProvider,
            JdbcClient jdbcClient
    ) {
        this.properties = properties;
        this.graphBuilder = graphBuilder;
        this.graphSyncServiceProvider = graphSyncServiceProvider;
        this.jdbcClient = jdbcClient;
    }

    @Override
    public void onCareerConfirmed(ConfirmedCareerEvent event) {
        if (!properties.graphSync().enabled()) {
            log.debug("그래프 동기화 훅 비활성화 상태 — PENDING 유지 (fileId={}, employeeId={})",
                    event.fileId(), event.employeeId());
            return;
        }
        GraphSyncService syncService = graphSyncServiceProvider.getIfAvailable();
        if (syncService == null) {
            log.warn("GraphSyncService 빈이 없어 그래프 동기화를 건너뜁니다 (fileId={}, employeeId={})",
                    event.fileId(), event.employeeId());
            return;
        }

        Optional<CareerGraph> graphOpt = graphBuilder.buildForEmployee(event.employeeId());
        if (graphOpt.isEmpty()) {
            log.warn("확정 경력 그래프를 조립할 대상 직원이 없습니다 (fileId={}, employeeId={})",
                    event.fileId(), event.employeeId());
            return;
        }

        updateJobGraphSyncStatus(event.latestJobId(), "RUNNING", null, null);
        try {
            syncService.sync(graphOpt.get(), LocalDate.now());
            updateJobGraphSyncStatus(event.latestJobId(), "SYNCED", event.graphTargetRevision(), null);
            log.info("HR 확정 경력 Neo4j 동기화 완료 (fileId={}, employeeId={}, revision={})",
                    event.fileId(), event.employeeId(), event.graphTargetRevision());
        } catch (RuntimeException e) {
            String errorMessage = sanitizeErrorMessage(e);
            updateJobGraphSyncStatus(event.latestJobId(), "FAILED", null, errorMessage);
            log.warn("HR 확정 경력 Neo4j 동기화 실패 — PostgreSQL 확정은 유지됨 (fileId={}, employeeId={}, reason={})",
                    event.fileId(), event.employeeId(), errorMessage);
        }
    }

    private void updateJobGraphSyncStatus(
            String jobId,
            String status,
            Integer appliedRevision,
            String errorMessage
    ) {
        if (jobId == null || jobId.isBlank()) {
            return;
        }
        if (appliedRevision != null) {
            jdbcClient.sql("""
                    UPDATE processing_job
                    SET graph_sync_status = ?,
                        graph_applied_revision = ?,
                        graph_sync_error = NULL,
                        graph_sync_updated_at = NOW()
                    WHERE id = ?
                    """)
                    .params(status, appliedRevision, jobId)
                    .update();
        } else {
            jdbcClient.sql("""
                    UPDATE processing_job
                    SET graph_sync_status = ?,
                        graph_sync_error = ?,
                        graph_sync_updated_at = NOW()
                    WHERE id = ?
                    """)
                    .params(status, errorMessage, jobId)
                    .update();
        }
    }

    private static String sanitizeErrorMessage(RuntimeException e) {
        String message = e.getMessage();
        if (message == null || message.isBlank()) {
            return e.getClass().getSimpleName();
        }
        String trimmed = message.trim();
        return trimmed.length() > 1000 ? trimmed.substring(0, 1000) : trimmed;
    }
}
