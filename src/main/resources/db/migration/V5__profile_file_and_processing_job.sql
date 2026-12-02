-- 경력 파일(profile_file) · AI 처리 작업(processing_job) 스키마 (#31, JEV-108).
-- 기준: docs/erd/jevra-erd-v3.dbml (ERD v3.4) + 2026-12-02 프론트 요청 반영(processing_job.auto_retry_count)

CREATE TABLE profile_file (
    id           TEXT        PRIMARY KEY,
    employee_id  TEXT        NOT NULL REFERENCES employee (id),
    input_kind   VARCHAR(20) NOT NULL CHECK (input_kind IN ('MARKDOWN', 'FORM')),
    file_name    TEXT,
    storage_path TEXT,
    sha256       VARCHAR(64) NOT NULL,
    version      INT         NOT NULL CHECK (version >= 1),
    status       VARCHAR(30) NOT NULL CHECK (status IN ('QUEUED', 'PROCESSING', 'REVIEW_REQUIRED', 'COMPLETED', 'FAILED')),
    is_active    BOOLEAN     NOT NULL DEFAULT FALSE,
    uploaded_by  BIGINT      NOT NULL REFERENCES users (id),
    uploaded_at  TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    CONSTRAINT uq_profile_file_employee_version UNIQUE (employee_id, version)
);

-- 직원당 활성 파일 최대 1건 보장
CREATE UNIQUE INDEX uq_profile_file_active_employee
    ON profile_file (employee_id)
    WHERE is_active = TRUE;

-- 실패(FAILED)하지 않은 동일 내용(SHA-256) 중복 업로드 차단 (실패 후 재업로드는 허용)
CREATE UNIQUE INDEX uq_profile_file_employee_sha256
    ON profile_file (employee_id, sha256)
    WHERE status <> 'FAILED';

CREATE INDEX idx_profile_file_status_uploaded_at
    ON profile_file (status, uploaded_at DESC);

CREATE INDEX idx_profile_file_uploaded_at
    ON profile_file (uploaded_at DESC);

CREATE TABLE processing_job (
    id                     TEXT        PRIMARY KEY,
    file_id                TEXT        NOT NULL REFERENCES profile_file (id) ON DELETE CASCADE,
    attempt                INT         NOT NULL CHECK (attempt >= 1),
    auto_retry_count       INT         NOT NULL DEFAULT 0 CHECK (auto_retry_count >= 0),
    status                 VARCHAR(20) NOT NULL CHECK (status IN ('QUEUED', 'RUNNING', 'SUCCEEDED', 'FAILED')),
    graph_sync_status      VARCHAR(20) NOT NULL DEFAULT 'NOT_REQUESTED'
        CHECK (graph_sync_status IN ('NOT_REQUESTED', 'PENDING', 'RUNNING', 'SYNCED', 'FAILED', 'SUPERSEDED')),
    catalog_version        TEXT,
    policy_version         TEXT,
    model_version          TEXT,
    deadline_at            TIMESTAMPTZ NOT NULL,
    graph_target_revision  INT         NOT NULL DEFAULT 1,
    graph_applied_revision INT,
    result_payload_sha256  VARCHAR(64),
    failure_stage          VARCHAR(30)
        CHECK (failure_stage IS NULL OR failure_stage IN ('PARSE', 'PREPROCESS', 'JUDGE', 'RETRY', 'OUTPUT', 'SAVE')),
    failure_code           TEXT,
    failure_message        TEXT,
    failure_retryable      BOOLEAN,
    usage_metrics          JSONB,
    started_at             TIMESTAMPTZ,
    finished_at            TIMESTAMPTZ,
    CONSTRAINT uq_processing_job_file_attempt UNIQUE (file_id, attempt)
);

CREATE INDEX idx_processing_job_status_deadline
    ON processing_job (status, deadline_at);

-- V4에서 선행 생성한 테이블의 source_file_id FK 연결
ALTER TABLE organization_membership
    ADD CONSTRAINT fk_org_membership_source_file
    FOREIGN KEY (source_file_id) REFERENCES profile_file (id);

ALTER TABLE project_client
    ADD CONSTRAINT fk_project_client_source_file
    FOREIGN KEY (source_file_id) REFERENCES profile_file (id);

ALTER TABLE project_domain
    ADD CONSTRAINT fk_project_domain_source_file
    FOREIGN KEY (source_file_id) REFERENCES profile_file (id);
