MATCH (employee)
WHERE (employee:Employee OR employee:DemoEmployee OR employee:SampleEmployee)
  AND toString(coalesce(employee.employeeId, employee.id)) = $employeeId
RETURN toString(coalesce(employee.employeeId, employee.id)) AS employeeId,
       employee.name AS name,
       coalesce(employee.careerYears, employee.totalYears, employee.profileCareerTotalYears) AS careerYears,
       COLLECT {
           MATCH (employee)-[:HAS_SKILL]->(skill)
           RETURN DISTINCT {
               skillId: toString(coalesce(skill.skillId, skill.id)), name: skill.name
           } AS skillInfo
           ORDER BY skillInfo.skillId
           LIMIT 50
       } AS skills,
       COLLECT {
           MATCH (employee)-[participation:PARTICIPATED_IN]->(project)
           RETURN DISTINCT {
               projectId: toString(coalesce(project.projectId, project.id)),
               name: project.name,
               roleIds: coalesce(participation.roleIds, participation.roles, []),
               skillIds: coalesce(participation.skillIds, []),
               start: participation.startDate,
               end: participation.endDate
           } AS projectInfo
           ORDER BY projectInfo.projectId
           LIMIT 50
       } AS projects

