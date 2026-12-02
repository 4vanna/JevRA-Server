package com.jevra.server.profile;

/** Neo4j 그래프 동기화 상태 ({@code processing_job.graph_sync_status}). */
public enum GraphSyncStatus {
    NOT_REQUESTED,
    PENDING,
    RUNNING,
    SYNCED,
    FAILED,
    SUPERSEDED
}
