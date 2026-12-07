MATCH (employee:Employee)
WHERE employee.employeeId = $employeeId
RETURN employee.employeeId AS employeeId,
       employee.name AS name,
       employee.careerYears AS careerYears,
       // 프로젝트 기술(S###)과 보유기술 표의 기술(MS###)은 따로 저장하므로 이름이 같으면 여기서 합친다.
       COLLECT {
           MATCH (employee)-[link:HAS_SKILL]->(skill)
           WITH skill.skillId AS skillId, skill.name AS name, link.origin AS origin
           // 표기가 다르면 표준 기술(S###)의 이름을 쓴다.
           ORDER BY CASE WHEN skillId STARTS WITH 'S' THEN 0 ELSE 1 END, skillId
           WITH toLower(trim(coalesce(name, skillId))) AS nameKey, head(collect(trim(name))) AS name,
                collect(DISTINCT skillId) AS skillIds, collect(DISTINCT origin) AS origins
           ORDER BY nameKey
           RETURN {skillIds: skillIds, name: name, origins: origins} AS skillInfo
       } AS skills,
       COLLECT {
           MATCH (employee)-[participation:PARTICIPATED_IN]->(project)
           RETURN DISTINCT {
               projectId: project.projectId,
               name: project.name,
               clientIds: COLLECT {
                   MATCH (project)-[:FOR_CLIENT]->(client:Client)
                   WHERE client.clientId IS NOT NULL
                   RETURN DISTINCT client.clientId AS clientId
                   ORDER BY clientId
               },
               domainIds: coalesce(project.domainIds, []),
               roleIds: coalesce(participation.roles, []),
               skillIds: coalesce(participation.skillIds, []),
               start: participation.startDate,
               end: participation.endDate,
               ongoing: coalesce(participation.ongoing, false)
           } AS projectInfo
           ORDER BY projectInfo.projectId
       } AS projects

