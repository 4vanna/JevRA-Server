// 후보 랭킹(JevRA-AI docs/chatbot_rank.md)에 보낼 근거. 기간은 YYYY-MM이고 모르면 null이다.
UNWIND $employeeIds AS employeeId
MATCH (employee:Employee {employeeId: employeeId})
RETURN employeeId,
       coalesce(employee.jobIds, []) AS jobIds,
       coalesce(employee.skillsetIds, []) AS skillsetIds,
       COLLECT {
           MATCH (employee)-[:HAS_SKILL]->(skill)
           WHERE skill.memberSkillId IS NOT NULL
           RETURN DISTINCT toString(skill.memberSkillId) AS memberSkillId
           ORDER BY memberSkillId
       } AS memberSkillIds,
       COLLECT {
           MATCH (employee)-[participation:PARTICIPATED_IN]->(project)
           WITH {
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
               start: substring(toString(participation.startDate), 0, 7),
               end: substring(toString(participation.endDate), 0, 7)
           } AS projectInfo
           ORDER BY coalesce(projectInfo.start, '') DESC, projectInfo.projectId
           RETURN projectInfo
       } AS projects
