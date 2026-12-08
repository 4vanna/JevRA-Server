-- Slack OIDC 로그인 및 후속 Slack DM 알림 수신자 매핑용 식별자 (#166, JEV-239).
-- 미연동 계정은 NULL을 허용하고, 연동된 (slack_team_id, slack_user_id) 쌍만 유일하게 제한한다.

ALTER TABLE users ADD COLUMN IF NOT EXISTS slack_team_id VARCHAR(64);
ALTER TABLE users ADD COLUMN IF NOT EXISTS slack_user_id VARCHAR(64);

CREATE UNIQUE INDEX IF NOT EXISTS uq_users_slack_identity
    ON users (slack_team_id, slack_user_id)
    WHERE slack_team_id IS NOT NULL AND slack_user_id IS NOT NULL;
