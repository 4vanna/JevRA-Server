-- 경력 파일(profile_file)과 경력 제출(profile_submission) 연결 및 팀장 승인 시각 추가 (#81, JEV-157).
-- 기준: API 명세서 v3.5 증분 설계 (API-019·020·060)

ALTER TABLE profile_file
    ADD COLUMN submission_id TEXT REFERENCES profile_submission (id),
    ADD COLUMN approved_at   TIMESTAMPTZ;

CREATE UNIQUE INDEX uq_profile_file_submission_id
    ON profile_file (submission_id)
    WHERE submission_id IS NOT NULL;
