-- 경력 제출(profile_submission) 스키마 (#80, JEV-156).
-- 기준: API 명세서 v3.5 증분 설계 (API-053~056) 및 ERD v3.5

CREATE TABLE profile_submission (
    id                     TEXT        PRIMARY KEY,
    employee_id            TEXT        NOT NULL REFERENCES employee (id),
    submitted_by_user_id   BIGINT      NOT NULL REFERENCES users (id),
    previous_submission_id TEXT        REFERENCES profile_submission (id),
    markdown_content       TEXT        NOT NULL,
    sha256                 VARCHAR(64) NOT NULL,
    status                 VARCHAR(30) NOT NULL
        CHECK (status IN ('SUBMITTED', 'REVISION_REQUESTED', 'RESUBMITTED', 'APPROVED_TO_HR')),
    revision_reason        TEXT,
    level_grant_reason     TEXT,
    reviewed_by_user_id    BIGINT      REFERENCES users (id),
    reviewed_at            TIMESTAMPTZ,
    profile_file_id        TEXT        REFERENCES profile_file (id),
    submitted_at           TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    updated_at             TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

-- 구성원당 팀장 검토 대기(SUBMITTED) 제출 건은 최대 1건 (409 SUBMISSION_ALREADY_PENDING DB 수준 보장)
CREATE UNIQUE INDEX uq_profile_submission_pending_employee
    ON profile_submission (employee_id)
    WHERE status = 'SUBMITTED';

CREATE INDEX idx_profile_submission_employee_submitted
    ON profile_submission (employee_id, submitted_at DESC, id DESC);

CREATE INDEX idx_profile_submission_status_submitted
    ON profile_submission (status, submitted_at DESC, id DESC);

CREATE INDEX idx_profile_submission_profile_file_id
    ON profile_submission (profile_file_id)
    WHERE profile_file_id IS NOT NULL;
