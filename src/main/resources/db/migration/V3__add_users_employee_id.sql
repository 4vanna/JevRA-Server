-- 계정–구성원 연결 컬럼 추가 (#35, JEV-112).
-- nullable이므로 미연결 계정은 여러 개 허용하고, 값이 있는 구성원 ID는 1:1로 유일하게 제한한다.

ALTER TABLE users ADD COLUMN IF NOT EXISTS employee_id VARCHAR(20);
CREATE UNIQUE INDEX IF NOT EXISTS uq_users_employee_id ON users (employee_id);
