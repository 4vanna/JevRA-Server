// 성장 점검 대상 직원의 스킬셋별 숙련도·직무 경력과 보유기술 숙련도.
// 스킬셋별 값은 직원 노드에 같은 순서의 목록으로 있다 (graph-upsert-employee.cypher). 모르는 값은 -1, 빈 문자열이다.
MATCH (employee:Employee {employeeId: $employeeId})
WITH employee, coalesce(employee.levelSkillsetIds, []) AS skillsetIds
RETURN employee.employeeId AS employeeId,
       employee.name AS name,
       employee.careerYears AS careerYears,
       [i IN range(0, size(skillsetIds) - 1) | {
           skillsetId: skillsetIds[i],
           jobId: CASE employee.levelJobIds[i] WHEN '' THEN null ELSE employee.levelJobIds[i] END,
           level: employee.skillsetLevels[i],
           careerMonths: CASE WHEN employee.skillsetCareerMonths[i] < 0 THEN null ELSE employee.skillsetCareerMonths[i] END,
           jobGradeId: CASE employee.levelJobGradeIds[i] WHEN '' THEN null ELSE employee.levelJobGradeIds[i] END
       }] AS skillsets,
       [(employee)-[hasSkill:HAS_SKILL]->(skill:Skill) WHERE hasSkill.proficiency IS NOT NULL
           | {memberSkillId: skill.skillId, proficiency: hasSkill.proficiency}] AS memberSkills
