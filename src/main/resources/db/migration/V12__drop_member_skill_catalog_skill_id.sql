-- member_skill_catalog.skill_id 제거: 보유기술은 표준 ID(member_skill_catalog.id, MS###)만 사용한다.
DROP INDEX IF EXISTS idx_member_skill_catalog_skill_id;
ALTER TABLE member_skill_catalog DROP COLUMN IF EXISTS skill_id;
