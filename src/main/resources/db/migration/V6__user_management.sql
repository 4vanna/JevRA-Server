-- HR 사용자 관리 (#79, JEV-155).
-- users: 소프트 삭제(is_active=false, deleted_at). ERD v3.4에 is_active가 있었으나 미적용이던 것을 반영한다.
-- employee: HR이 지정한 대표 직무(current_job_id)와 직책(position). 경력기술서에서 정규화된 직무(employee_job_skillset)와 별개다.

ALTER TABLE users ADD COLUMN IF NOT EXISTS is_active  BOOLEAN NOT NULL DEFAULT TRUE;
ALTER TABLE users ADD COLUMN IF NOT EXISTS deleted_at TIMESTAMPTZ;

ALTER TABLE employee ADD COLUMN IF NOT EXISTS current_job_id TEXT REFERENCES job (id);
ALTER TABLE employee ADD COLUMN IF NOT EXISTS position       VARCHAR(50);

CREATE INDEX IF NOT EXISTS idx_employee_current_job_id ON employee (current_job_id) WHERE current_job_id IS NOT NULL;
