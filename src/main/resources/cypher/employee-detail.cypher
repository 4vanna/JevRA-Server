MATCH (employee)
WHERE (employee:Employee OR employee:DemoEmployee OR employee:SampleEmployee)
  AND toString(coalesce(employee.employeeId, employee.id)) = $employeeId
RETURN toString(coalesce(employee.employeeId, employee.id)) AS employeeId,
       employee.name AS name,
       coalesce(employee.careerYears, employee.totalYears, employee.profileCareerTotalYears) AS careerYears,
       // 프로젝트 기술(S###)과 보유기술 표의 기술(MS###)은 따로 저장하므로 이름이 같으면 여기서 합친다.
       COLLECT {
           MATCH (employee)-[link:HAS_SKILL]->(skill)
           WITH toString(coalesce(skill.skillId, skill.id)) AS skillId, skill.name AS name, link.origin AS origin
           ORDER BY skillId
           WITH toLower(coalesce(name, skillId)) AS nameKey, head(collect(name)) AS name,
                collect(DISTINCT skillId) AS skillIds, collect(DISTINCT origin) AS origins
           ORDER BY nameKey
           RETURN {skillIds: skillIds, name: name, origins: origins} AS skillInfo
       } AS skills,
       COLLECT {
           MATCH (employee)-[participation:PARTICIPATED_IN]->(project)
           RETURN DISTINCT {
               projectId: toString(coalesce(project.projectId, project.id)),
               name: project.name,
               roleIds: coalesce(participation.roles, []),
               skillIds: coalesce(participation.skillIds, []),
               start: participation.startDate,
               end: participation.endDate
           } AS projectInfo
           ORDER BY projectInfo.projectId
       } AS projects

