MATCH (project:Project {projectId: $projectId})
// 프로젝트→기술 관계는 그래프에 없다(Confluence 관계 정의). 참여 관계에 기록된 기술을 필요 기술로 본다.
CALL {
    WITH project
    OPTIONAL MATCH ()-[participation:PARTICIPATED_IN]->(project)
    UNWIND coalesce(participation.skillIds, []) AS skillId
    RETURN collect(DISTINCT toString(skillId)) AS requiredSkillIds
}
UNWIND requiredSkillIds AS requiredSkillId
MATCH (employee:Employee)
WHERE employee.employeeId IS NOT NULL
  // 다른 조건으로 먼저 찾은 사람이 있으면 그 안에서만 찾는다.
  AND ($employeeIds IS NULL OR employee.employeeId IN $employeeIds)
  AND (
      EXISTS {
          MATCH (employee)-[:HAS_SKILL]->(skill)
          WHERE skill.skillId = requiredSkillId
      }
      OR EXISTS {
          MATCH (employee)-[participation:PARTICIPATED_IN]->()
          WHERE requiredSkillId IN coalesce(participation.skillIds, [])
      }
  )
WITH employee, requiredSkillIds, collect(DISTINCT requiredSkillId) AS matched
RETURN employee.employeeId AS employeeId,
       employee.name AS name,
       employee.careerYears AS careerYears,
       matched AS matchedSkillIds,
       size(matched) AS matchedSkillCount,
       size(requiredSkillIds) AS requiredSkillCount
ORDER BY matchedSkillCount DESC, employeeId
LIMIT $limit

