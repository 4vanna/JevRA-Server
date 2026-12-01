MATCH (project)
WHERE (project:Project OR project:DemoProject OR project:SampleProject)
  AND toString(coalesce(project.projectId, project.id)) = $projectId
// 프로젝트→기술 관계는 그래프에 없다(Confluence 관계 정의). 참여 관계에 기록된 기술을 필요 기술로 본다.
CALL {
    WITH project
    OPTIONAL MATCH ()-[participation:PARTICIPATED_IN]->(project)
    UNWIND coalesce(participation.skillIds, []) AS skillId
    RETURN collect(DISTINCT toString(skillId)) AS requiredSkillIds
}
UNWIND requiredSkillIds AS requiredSkillId
MATCH (employee)
WHERE (employee:Employee OR employee:DemoEmployee OR employee:SampleEmployee)
  AND coalesce(employee.employeeId, employee.id) IS NOT NULL
  // 다른 조건으로 먼저 찾은 사람이 있으면 그 안에서만 찾는다.
  AND ($employeeIds IS NULL OR toString(coalesce(employee.employeeId, employee.id)) IN $employeeIds)
  AND (
      EXISTS {
          MATCH (employee)-[:HAS_SKILL]->(skill)
          WHERE toString(coalesce(skill.skillId, skill.id)) = requiredSkillId
      }
      OR EXISTS {
          MATCH (employee)-[participation:PARTICIPATED_IN]->()
          WHERE requiredSkillId IN coalesce(participation.skillIds, [])
      }
  )
WITH employee, requiredSkillIds, collect(DISTINCT requiredSkillId) AS matched
RETURN toString(coalesce(employee.employeeId, employee.id)) AS employeeId,
       employee.name AS name,
       coalesce(employee.careerYears, employee.totalYears, employee.profileCareerTotalYears) AS careerYears,
       matched AS matchedSkillIds,
       size(matched) AS matchedSkillCount,
       size(requiredSkillIds) AS requiredSkillCount
ORDER BY matchedSkillCount DESC, employeeId
LIMIT $limit

