package com.jevra.server.review;

import com.jevra.server.graph.CareerGraph;
import com.jevra.server.graph.GraphSyncService;
import com.jevra.server.service.GraphBrowseService;
import java.time.LocalDate;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/**
 * HR 확정 완료 후 #56 {@link GraphSyncService}를 조건부로 호출하는 {@link ConfirmedCareerHook} 기본 구현체.
 *
 * <p>{@code jevra.review.graph-sync.enabled=true}이고 {@link GraphSyncService} 빈이 존재할 때만
 * 확정 경력 테이블에서 {@link CareerGraph}를 조립해 Neo4j에 반영하고
 * {@code processing_job.graph_sync_status}를 {@code RUNNING → SYNCED/FAILED}로 기록한다.
 * 반영할 수 없는 경우(동기화 꺼짐, 서비스 없음, 그래프 조립 실패)에도 {@code FAILED}와 사유를 남겨
 * {@code PENDING}에 멈추지 않고 재시도 API(API-026)로 다시 시도할 수 있게 한다.
 */
@Component
public class GraphSyncConfirmedCareerHook implements ConfirmedCareerHook {

    static final String DISABLED_MESSAGE = "그래프 동기화가 꺼져 있어 Neo4j에 반영하지 못했습니다.";
    static final String UNAVAILABLE_MESSAGE = "그래프 동기화 서비스(Neo4j)를 사용할 수 없어 반영하지 못했습니다.";
    static final String NO_EMPLOYEE_MESSAGE = "확정 경력 그래프를 만들 구성원을 찾지 못했습니다.";

    private static final Logger log = LoggerFactory.getLogger(GraphSyncConfirmedCareerHook.class);

    private final ReviewProperties properties;
    private final ConfirmedCareerGraphBuilder graphBuilder;
    private final ObjectProvider<GraphSyncService> graphSyncServiceProvider;
    private final JdbcClient jdbcClient;
    private final ObjectProvider<GraphBrowseService> graphBrowseServiceProvider;

    public GraphSyncConfirmedCareerHook(
            ReviewProperties properties,
            ConfirmedCareerGraphBuilder graphBuilder,
            ObjectProvider<GraphSyncService> graphSyncServiceProvider,
            JdbcClient jdbcClient
    ) {
        this(properties, graphBuilder, graphSyncServiceProvider, jdbcClient, null);
    }

    @Autowired
    public GraphSyncConfirmedCareerHook(
            ReviewProperties properties,
            ConfirmedCareerGraphBuilder graphBuilder,
            ObjectProvider<GraphSyncService> graphSyncServiceProvider,
            JdbcClient jdbcClient,
            ObjectProvider<GraphBrowseService> graphBrowseServiceProvider
    ) {
        this.properties = properties;
        this.graphBuilder = graphBuilder;
        this.graphSyncServiceProvider = graphSyncServiceProvider;
        this.jdbcClient = jdbcClient;
        this.graphBrowseServiceProvider = graphBrowseServiceProvider;
    }

    @Override
    public void onCareerConfirmed(ConfirmedCareerEvent event) {
        if (!properties.graphSync().enabled()) {
            fail(event, DISABLED_MESSAGE);
            return;
        }
        GraphSyncService syncService = graphSyncServiceProvider.getIfAvailable();
        if (syncService == null) {
            fail(event, UNAVAILABLE_MESSAGE);
            return;
        }

        updateJobGraphSyncStatus(event.latestJobId(), "RUNNING", null, null);
        String errorMessage;
        try {
            Optional<CareerGraph> graphOpt = graphBuilder.buildForEmployee(event.employeeId());
            if (graphOpt.isPresent()) {
                syncService.sync(graphOpt.get(), LocalDate.now());
                updateJobGraphSyncStatus(event.latestJobId(), "SYNCED", event.graphTargetRevision(), null);
                if (graphBrowseServiceProvider != null) {
                    graphBrowseServiceProvider.ifAvailable(GraphBrowseService::evictOverviewCache);
                }
                log.info("HR 확정 경력 Neo4j 동기화 완료 (fileId={}, employeeId={}, revision={})",
                        event.fileId(), event.employeeId(), event.graphTargetRevision());
                return;
            }
            errorMessage = NO_EMPLOYEE_MESSAGE;
        } catch (RuntimeException e) {
            // 그래프 조립 실패도 동기화 실패와 똑같이 FAILED로 남긴다.
            errorMessage = sanitizeErrorMessage(e);
        }
        fail(event, errorMessage);
    }

    /** 반영하지 못한 이유를 남긴다. PostgreSQL 확정은 그대로 두고 재시도 API로 다시 시도할 수 있다. */
    private void fail(ConfirmedCareerEvent event, String errorMessage) {
        updateJobGraphSyncStatus(event.latestJobId(), "FAILED", null, errorMessage);
        log.warn("HR 확정 경력 Neo4j 동기화 실패 — PostgreSQL 확정은 유지됨 (fileId={}, employeeId={}, reason={})",
                event.fileId(), event.employeeId(), errorMessage);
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
