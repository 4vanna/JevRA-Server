-- Google 로그인 연결 (JEV-83 / PR #50).
-- RDS에 이미 users 테이블이 있는 경우에도 baseline(V1) 이후 안전하게 적용되도록 IF NOT EXISTS를 사용한다.

ALTER TABLE users ADD COLUMN IF NOT EXISTS google_id VARCHAR(255);
CREATE UNIQUE INDEX IF NOT EXISTS uq_users_google_id ON users (google_id);
