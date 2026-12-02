-- AI 정규화 결과(원문 행·검토 묶음·판정 이력) 스키마 (#64, JEV-134).
-- 기준: docs/erd/jevra-erd-v3.dbml (ERD v3.4) + #64 mention_payload 컬럼 + #63 decision_log FK 연결

-- =========================================================
-- 1. 원문 추출 행 (source_row)
-- =========================================================

CREATE TABLE source_row (
    id          TEXT  PRIMARY KEY,
    file_id     TEXT  NOT NULL REFERENCES profile_file (id) ON DELETE CASCADE,
    employee_id TEXT  NOT NULL REFERENCES employee (id),
    line        INT   NOT NULL CHECK (line >= 0),
    section     TEXT  NOT NULL,
    subsection  TEXT,
    cells       JSONB NOT NULL DEFAULT '{}'::jsonb CHECK (jsonb_typeof(cells) = 'object'),
    CONSTRAINT uq_source_row_file_line UNIQUE (file_id, line)
);

CREATE INDEX idx_source_row_employee_id ON source_row (employee_id);

-- =========================================================
-- 2. HR 묶음 검토 그룹 (review_cluster)
-- =========================================================

CREATE TABLE review_cluster (
    id                   TEXT        PRIMARY KEY,
    entity_type          VARCHAR(30) NOT NULL CHECK (entity_type IN (
        'CLIENT', 'PROJECT', 'ROLE', 'SKILL', 'CERTIFICATION',
        'TEAM', 'DOMAIN', 'JOB', 'JOB_GRADE', 'SKILLSET', 'MEMBER_SKILL'
    )),
    cluster_key          TEXT        NOT NULL,
    representative_text  TEXT        NOT NULL,
    mention_count        INT         NOT NULL DEFAULT 0 CHECK (mention_count >= 0),
    employee_count       INT         NOT NULL DEFAULT 0 CHECK (employee_count >= 0),
    status               VARCHAR(20) NOT NULL DEFAULT 'PENDING'
        CHECK (status IN ('PENDING', 'CONFIRMED', 'EXCLUDED')),
    resolved_standard_id TEXT,
    resolved_by          BIGINT      REFERENCES users (id),
    resolved_at          TIMESTAMPTZ,
    version              INT         NOT NULL DEFAULT 1 CHECK (version >= 1),
    CONSTRAINT uq_review_cluster_type_key UNIQUE (entity_type, cluster_key)
);

CREATE INDEX idx_review_cluster_status_type ON review_cluster (status, entity_type);

-- =========================================================
-- 3. 정규화 판정 · 검토 이력 (decision_log, append-only)
-- =========================================================

CREATE TABLE decision_log (
    id                     TEXT          PRIMARY KEY,
    job_id                 TEXT          REFERENCES processing_job (id),
    source_row_id          TEXT          NOT NULL REFERENCES source_row (id) ON DELETE CASCADE,
    review_cluster_id      TEXT          REFERENCES review_cluster (id),
    mention_id             TEXT          NOT NULL,
    source_field           TEXT          NOT NULL,
    fragment_index         INT,
    raw_text               TEXT          NOT NULL,
    entity_type            VARCHAR(30)   NOT NULL CHECK (entity_type IN (
        'CLIENT', 'PROJECT', 'ROLE', 'SKILL', 'CERTIFICATION',
        'TEAM', 'DOMAIN', 'JOB', 'JOB_GRADE', 'SKILLSET', 'MEMBER_SKILL'
    )),
    standard_id            TEXT,
    status                 VARCHAR(30)   NOT NULL
        CHECK (status IN ('AUTO_CONFIRMED', 'REVIEW_REQUIRED', 'HR_CONFIRMED', 'EXCLUDED')),
    hr_reason              VARCHAR(30)
        CHECK (hr_reason IS NULL OR hr_reason IN ('NEW', 'UNDECIDABLE', 'LOW_CONFIDENCE', 'ERROR')),
    method                 VARCHAR(30)   NOT NULL
        CHECK (method IN ('ALIAS', 'RULE', 'JEV', 'JEV_RETRY', 'ERROR', 'HR')),
    confidence             NUMERIC(5, 4)
        CHECK (confidence IS NULL OR (confidence >= 0 AND confidence <= 1)),
    initial_model_decision TEXT,
    model_version          TEXT,
    candidate_ids          JSONB         NOT NULL DEFAULT '[]'::jsonb
        CHECK (jsonb_typeof(candidate_ids) = 'array'),
    mention_payload        JSONB,
    evidence_sentence      TEXT,
    reason                 TEXT,
    actor_user_id          BIGINT        REFERENCES users (id),
    previous_decision_id   TEXT          REFERENCES decision_log (id),
    is_latest              BOOLEAN       NOT NULL DEFAULT TRUE,
    created_at             TIMESTAMPTZ   NOT NULL DEFAULT NOW(),
    approved_project_id    TEXT          REFERENCES project (id),
    approved_client_kind   TEXT,

    CHECK (
        status <> 'HR_CONFIRMED'
        OR (method = 'HR' AND actor_user_id IS NOT NULL AND standard_id IS NOT NULL)
    ),
    CHECK (
        CASE
            WHEN approved_project_id IS NOT NULL AND entity_type = 'CLIENT'
                THEN approved_client_kind IS NOT NULL
                     AND approved_client_kind IN ('FINAL_CUSTOMER', 'CONTRACTING_PARTY')
            ELSE approved_client_kind IS NULL
        END
    ),
    CHECK (
        approved_project_id IS NULL
        OR (status = 'HR_CONFIRMED' AND entity_type IN ('CLIENT', 'DOMAIN', 'SKILL'))
    ),

    -- 복합 FK 참조 대상 유니크 제약 (ERD v3.4)
    CONSTRAINT uq_decision_client_approval
        UNIQUE (id, status, approved_project_id, standard_id, approved_client_kind),
    CONSTRAINT uq_decision_project_approval
        UNIQUE (id, status, approved_project_id, standard_id),
    CONSTRAINT uq_decision_alias_approval
        UNIQUE (id, status, entity_type, standard_id)
);

-- 동일 원문 조각당 최신 판정(is_latest = true) 최대 1건 보장
CREATE UNIQUE INDEX uq_decision_log_latest
    ON decision_log (source_row_id, source_field, COALESCE(fragment_index, -1))
    WHERE is_latest = TRUE;

CREATE INDEX idx_decision_log_source_row_id
    ON decision_log (source_row_id);

CREATE INDEX idx_decision_log_job_id
    ON decision_log (job_id)
    WHERE job_id IS NOT NULL;

CREATE INDEX idx_decision_log_review_cluster_id
    ON decision_log (review_cluster_id)
    WHERE review_cluster_id IS NOT NULL;

CREATE INDEX idx_decision_log_latest_filter
    ON decision_log (status, entity_type, created_at DESC)
    WHERE is_latest = TRUE;

CREATE INDEX idx_decision_log_created_at
    ON decision_log (created_at DESC);

-- =========================================================
-- 4. processing_job 파일당 활성(QUEUED/RUNNING) 작업 최대 1건 보장
-- =========================================================

CREATE UNIQUE INDEX uq_processing_job_active_file
    ON processing_job (file_id)
    WHERE status IN ('QUEUED', 'RUNNING');

-- =========================================================
-- 5. V4 선행 테이블의 decision_log / review_cluster FK 연결
--    기존 DB(V4~V6)에 API-013 등으로 선행 저장된 레거시 decision_id가 있어도
--    마이그레이션이 실패하지 않도록 NOT VALID로 추가한다(신규 INSERT/UPDATE는 즉시 검증).
-- =========================================================

ALTER TABLE entity_alias
    ADD CONSTRAINT fk_entity_alias_decision_approval
    FOREIGN KEY (decision_id, source, entity_type, standard_id)
    REFERENCES decision_log (id, status, entity_type, standard_id)
    NOT VALID;

ALTER TABLE entity_alias
    ADD CONSTRAINT fk_entity_alias_cluster
    FOREIGN KEY (cluster_id) REFERENCES review_cluster (id)
    NOT VALID;

ALTER TABLE organization_membership
    ADD CONSTRAINT fk_org_membership_decision
    FOREIGN KEY (decision_id) REFERENCES decision_log (id)
    NOT VALID;

ALTER TABLE project_client
    ADD CONSTRAINT fk_project_client_decision
    FOREIGN KEY (decision_id, source, project_id, client_id, relationship_kind)
    REFERENCES decision_log (id, status, approved_project_id, standard_id, approved_client_kind)
    NOT VALID;

ALTER TABLE project_domain
    ADD CONSTRAINT fk_project_domain_decision
    FOREIGN KEY (decision_id, source, project_id, domain_id)
    REFERENCES decision_log (id, status, approved_project_id, standard_id)
    NOT VALID;
