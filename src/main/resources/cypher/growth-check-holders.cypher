// 성장 점검 비교군: 전사에서 같은 스킬셋($basis = 'SKILLSET') 또는 같은 보유기술($basis = 'MEMBER_SKILL')을 가진 직원.
// 조회 범위 밖 직원을 가리는 일은 GraphSearchService가 한다. 경력을 모르는 직원은 점을 찍을 수 없어 뺀다.
MATCH (employee:Employee)
WHERE $basis = 'SKILLSET' AND $id IN coalesce(employee.levelSkillsetIds, [])
WITH employee, [i IN range(0, size(employee.levelSkillsetIds) - 1) WHERE employee.levelSkillsetIds[i] = $id][0] AS i
WHERE employee.skillsetCareerMonths[i] >= 0
RETURN employee.employeeId AS employeeId,
       employee.name AS name,
       employee.skillsetCareerMonths[i] / 12.0 AS years,
       employee.skillsetLevels[i] AS level,
       CASE employee.levelJobGradeIds[i] WHEN '' THEN null ELSE employee.levelJobGradeIds[i] END AS grade
UNION ALL
MATCH (employee:Employee)-[hasSkill:HAS_SKILL]->(:Skill {skillId: $id})
WHERE $basis = 'MEMBER_SKILL' AND hasSkill.proficiency IS NOT NULL AND employee.careerYears IS NOT NULL
RETURN employee.employeeId AS employeeId,
       employee.name AS name,
       employee.careerYears AS years,
       hasSkill.proficiency AS level,
       null AS grade
