MATCH (employee:Employee {employeeId: $employeeId})
UNWIND $rows AS row
MERGE (skill:Skill {skillId: row.skillId})
SET skill.name = row.name,
    skill.kind = row.kind,
    // memberSkillIds 검색은 보유기술 표의 기술(MS###)만 대상으로 한다.
    skill.memberSkillId = CASE row.origin WHEN 'PROFILE' THEN row.skillId END
MERGE (employee)-[hasSkill:HAS_SKILL]->(skill)
SET hasSkill.origin = row.origin,
    hasSkill.sourceRowIds = row.sourceRowIds,
    hasSkill.source = row.source,
    hasSkill.confidence = row.confidence
