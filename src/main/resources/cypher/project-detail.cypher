MATCH (project)
WHERE (project:Project OR project:DemoProject OR project:SampleProject)
  AND toString(coalesce(project.projectId, project.id)) = $projectId
RETURN toString(coalesce(project.projectId, project.id)) AS projectId,
       project.name AS name,
       project.domainId AS domainId,
       COLLECT {
           MATCH (project)-[:REQUIRES_SKILL]->(skill)
           RETURN DISTINCT {
               skillId: toString(coalesce(skill.skillId, skill.id)), name: skill.name
           } AS skillInfo
           ORDER BY skillInfo.skillId
           LIMIT 50
       } AS requiredSkills,
       COLLECT {
           MATCH (employee)-[participation:PARTICIPATED_IN]->(project)
           RETURN DISTINCT {
               employeeId: toString(coalesce(employee.employeeId, employee.id)),
               name: employee.name,
               roleIds: coalesce(participation.roleIds, participation.roles, [])
           } AS participant
           ORDER BY participant.employeeId
           LIMIT 50
       } AS participants

