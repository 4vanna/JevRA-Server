-- processing_job의 Neo4j 그래프 반영 실패 사유 및 상태 갱신 시각 추적 (#107, JEV-167).
-- 기준: API 기본 명세서 v3.4 (API-025·026)

ALTER TABLE processing_job
    ADD COLUMN graph_sync_error      TEXT,
    ADD COLUMN graph_sync_updated_at TIMESTAMPTZ;
