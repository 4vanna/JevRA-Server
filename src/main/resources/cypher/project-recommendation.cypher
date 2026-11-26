MATCH (project)
WHERE (project:Project OR project:DemoProject OR project:SampleProject)
  AND toString(coalesce(project.projectId, project.id)) = $projectId
CALL {
    WITH project
    OPTIONAL MATCH (project)-[:REQUIRES_SKILL]->(required)
    WITH project,
         [value IN collect(DISTINCT toString(coalesce(required.skillId, required.id)))
          WHERE value IS NOT NULL] AS explicitSkillIds
    OPTIONAL MATCH ()-[participation:PARTICIPATED_IN]->(project)
    WITH explicitSkillIds,
         reduce(values = [], item IN collect(coalesce(participation.skillIds, [])) | values + item)
         AS participationSkillIds
    UNWIND CASE WHEN size(explicitSkillIds) > 0 THEN explicitSkillIds ELSE participationSkillIds END AS skillId
    RETURN collect(DISTINCT skillId) AS requiredSkillIds
}
UNWIND requiredSkillIds AS requiredSkillId
MATCH (employee)
WHERE (employee:Employee OR employee:DemoEmployee OR employee:SampleEmployee)
  AND coalesce(employee.employeeId, employee.id) IS NOT NULL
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

