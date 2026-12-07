// 역량 분포 집계(skill_distribution, 막대그래프용) 원천 조회.
// 조건에 맞는 직원별로 보유기술·참여 이력(프로젝트 필터 적용)·직무·스킬셋을 꺼내 Java에서 직원당 1회씩 집계한다.
MATCH (employee:Employee)
WHERE employee.employeeId IN $employeeIds
WITH employee,
     (size($projectIds) > 0 OR size($clientIds) > 0 OR size($domainIds) > 0
      OR size($roleIds) > 0
      OR $periodFrom IS NOT NULL OR $periodTo IS NOT NULL
      OR $endedBefore IS NOT NULL OR $ongoingAt IS NOT NULL) AS projectFiltered
RETURN employee.employeeId AS employeeId,
       coalesce(employee.jobIds, []) AS jobIds,
       coalesce(employee.skillsetIds, []) AS skillsetIds,
       CASE WHEN projectFiltered THEN [] ELSE COLLECT {
           MATCH (employee)-[:HAS_SKILL]->(skill)
           WITH coalesce(skill.skillId, skill.memberSkillId) AS sid, skill.name AS sname
           WHERE sid IS NOT NULL
           RETURN DISTINCT {id: toString(sid), name: sname} AS skillInfo
       } END AS profileSkills,
       COLLECT {
           MATCH (employee)-[p:PARTICIPATED_IN]->(project:Project)
           WHERE (size($projectIds) = 0 OR project.projectId IN $projectIds)
             AND (size($roleIds) = 0 OR any(r IN $roleIds WHERE r IN coalesce(p.roles, [])))
             AND (size($domainIds) = 0
                  OR any(domainId IN coalesce(project.domainIds, []) WHERE toString(domainId) IN $domainIds))
             AND (size($clientIds) = 0 OR EXISTS {
                 MATCH (project)-[:FOR_CLIENT]->(c:Client)
                 WHERE c.clientId IN $clientIds
             })
             AND (($periodFrom IS NULL AND $periodTo IS NULL) OR p.startDate IS NOT NULL)
             AND ($periodFrom IS NULL
                  OR coalesce(p.ongoing, false)
                  OR substring(toString(p.startDate), 0, 7) >= $periodFrom
                  OR substring(toString(p.endDate), 0, 7) >= $periodFrom)
             AND ($periodTo IS NULL
                  OR substring(toString(p.startDate), 0, 7) <= $periodTo)
             AND ($endedBefore IS NULL
                  OR (NOT coalesce(p.ongoing, false)
                      AND p.endDate IS NOT NULL
                      AND substring(toString(p.endDate), 0, 10) < $endedBefore))
             AND ($ongoingAt IS NULL
                  OR coalesce(p.ongoing, false)
                  OR (p.endDate IS NOT NULL
                      AND substring(toString(p.endDate), 0, 10) >= $ongoingAt
                      AND (p.startDate IS NULL
                           OR substring(toString(p.startDate), 0, 10) <= $ongoingAt)))
           RETURN {
               skillIds: coalesce(p.skillIds, []),
               roleIds: coalesce(p.roles, []),
               domainIds: coalesce(project.domainIds, []),
               clients: COLLECT {
                   MATCH (project)-[:FOR_CLIENT]->(c:Client)
                   WHERE c.clientId IS NOT NULL
                   RETURN DISTINCT {id: toString(c.clientId), name: c.name}
               }
           } AS part
       } AS participations
