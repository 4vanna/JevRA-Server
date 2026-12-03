MATCH (project)
WHERE (project:Project OR project:DemoProject OR project:SampleProject)
  AND coalesce(project.projectId, project.id) IS NOT NULL
  AND (size($projectIds) = 0 OR toString(coalesce(project.projectId, project.id)) IN $projectIds)
  AND (size($domainIds) = 0
       OR any(domainId IN coalesce(project.domainIds, [project.domainId]) WHERE toString(domainId) IN $domainIds))
  AND (size($clientIds) = 0 OR EXISTS {
      MATCH (project)-[:FOR_CLIENT]->(client)
      WHERE toString(coalesce(client.clientId, client.companyId, client.id)) IN $clientIds
  })
  AND (size($roleIds) = 0 OR EXISTS {
      MATCH ()-[participation:PARTICIPATED_IN]->(project)
      WHERE any(roleId IN $roleIds WHERE roleId IN coalesce(participation.roles, []))
  })
  AND (size($skillIds) = 0
       OR ($skillMatch = 'all' AND all(skillId IN $skillIds WHERE EXISTS {
           MATCH ()-[participation:PARTICIPATED_IN]->(project)
           WHERE skillId IN coalesce(participation.skillIds, [])
       }))
       OR ($skillMatch = 'any' AND any(skillId IN $skillIds WHERE EXISTS {
           MATCH ()-[participation:PARTICIPATED_IN]->(project)
           WHERE skillId IN coalesce(participation.skillIds, [])
       })))
  AND (($periodFrom IS NULL AND $periodTo IS NULL) OR EXISTS {
      MATCH ()-[participation:PARTICIPATED_IN]->(project)
      WHERE participation.startDate IS NOT NULL
        AND ($periodFrom IS NULL
             OR participation.ongoing
             OR substring(toString(participation.startDate), 0, 7) >= $periodFrom
             OR substring(toString(participation.endDate), 0, 7) >= $periodFrom)
        AND ($periodTo IS NULL
             OR substring(toString(participation.startDate), 0, 7) <= $periodTo)
  })
  // 프로젝트 자체의 상태가 없어 참여 기록으로 추정한다. 종료일이 하나도 없으면 끝났는지 알 수 없어 제외한다.
  AND ($endedBefore IS NULL OR (
      EXISTS {
          MATCH ()-[participation:PARTICIPATED_IN]->(project)
          WHERE participation.endDate IS NOT NULL
      }
      AND NOT EXISTS {
          MATCH ()-[participation:PARTICIPATED_IN]->(project)
          WHERE participation.ongoing OR substring(toString(participation.endDate), 0, 10) >= $endedBefore
      }
  ))
WITH project, toString(coalesce(project.projectId, project.id)) AS projectId
ORDER BY projectId
LIMIT $limit
RETURN projectId,
       project.name AS name,
       // 도메인은 프로젝트 속성 리스트(domainIds). 데모 데이터의 단일 domainId도 읽는다.
       [domainId IN coalesce(project.domainIds, [project.domainId]) WHERE domainId IS NOT NULL
        | toString(domainId)] AS domainIds,
       // 프로젝트→기술 관계는 그래프에 없다(Confluence 관계 정의). 참여 관계에 기록된 기술로 대신한다.
       COLLECT {
           MATCH ()-[participation:PARTICIPATED_IN]->(project)
           UNWIND coalesce(participation.skillIds, []) AS usedSkillId
           WITH DISTINCT toString(usedSkillId) AS skillId
           OPTIONAL MATCH (skill)
           WHERE (skill:Skill OR skill:DemoSkill OR skill:SampleSkill)
             AND toString(coalesce(skill.skillId, skill.id)) = skillId
           WITH skillId, head(collect(skill.name)) AS name
           ORDER BY skillId
           RETURN {skillId: skillId, name: name} AS skillInfo
       } AS requiredSkills,
       // 역할을 물으면 그 역할로 참여한 사람만 보여준다. 여러 번 참여한 사람은 역할을 합쳐 한 번만 보여준다.
       COLLECT {
           MATCH (employee)-[participation:PARTICIPATED_IN]->(project)
           WHERE (size($roleIds) = 0 OR any(roleId IN $roleIds WHERE roleId IN coalesce(participation.roles, [])))
             // 조회 범위 밖 직원은 참여자로 보여주지 않는다. $employeeIds가 null이면 전체 직원이다.
             AND ($employeeIds IS NULL OR toString(coalesce(employee.employeeId, employee.id)) IN $employeeIds)
           WITH employee, toString(coalesce(employee.employeeId, employee.id)) AS employeeId,
                collect(coalesce(participation.roles, [])) AS roleLists
           ORDER BY employeeId
           RETURN {
               employeeId: employeeId,
               name: employee.name,
               roleIds: reduce(found = [], roles IN roleLists | found + [role IN roles WHERE NOT role IN found])
           } AS participant
       } AS participants
ORDER BY projectId
