MATCH (project:Project)
WHERE project.projectId IS NOT NULL
  AND (size($projectIds) = 0 OR project.projectId IN $projectIds)
  AND (size($domainIds) = 0
       OR any(domainId IN coalesce(project.domainIds, []) WHERE toString(domainId) IN $domainIds))
  AND (size($clientIds) = 0 OR EXISTS {
      MATCH (project)-[:FOR_CLIENT]->(client)
      WHERE client.clientId IN $clientIds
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
  AND (size($personSkills) = 0
       OR all(skillGroup IN $personSkills WHERE EXISTS {
           MATCH ()-[participation:PARTICIPATED_IN]->(project)
           WHERE any(skillId IN skillGroup WHERE skillId IN coalesce(participation.skillIds, []))
       }))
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
  AND ($ongoingAt IS NULL OR EXISTS {
      MATCH ()-[participation:PARTICIPATED_IN]->(project)
      WHERE coalesce(participation.ongoing, false)
         OR (participation.endDate IS NOT NULL
             AND substring(toString(participation.endDate), 0, 10) >= $ongoingAt
             AND (participation.startDate IS NULL
                  OR substring(toString(participation.startDate), 0, 10) <= $ongoingAt))
  })
WITH project, project.projectId AS projectId
ORDER BY projectId
LIMIT $limit
RETURN projectId,
       project.name AS name,
       // 도메인은 프로젝트 속성 리스트(domainIds)다.
       [domainId IN coalesce(project.domainIds, []) WHERE domainId IS NOT NULL
        | toString(domainId)] AS domainIds,
       // 프로젝트→기술 관계는 그래프에 없다(Confluence 관계 정의). 참여 관계에 기록된 기술로 대신한다.
       COLLECT {
           MATCH ()-[participation:PARTICIPATED_IN]->(project)
           UNWIND coalesce(participation.skillIds, []) AS usedSkillId
           WITH DISTINCT toString(usedSkillId) AS skillId
           OPTIONAL MATCH (skill:Skill {skillId: skillId})
           WITH skillId, head(collect(skill.name)) AS name
           ORDER BY skillId
           RETURN {skillId: skillId, name: name} AS skillInfo
       } AS requiredSkills,
       // 역할을 물으면 그 역할로 참여한 사람만 보여준다. 여러 번 참여한 사람은 역할을 합쳐 한 번만 보여준다.
       COLLECT {
           MATCH (employee)-[participation:PARTICIPATED_IN]->(project)
           WHERE (size($roleIds) = 0 OR any(roleId IN $roleIds WHERE roleId IN coalesce(participation.roles, [])))
             // 조회 범위 밖 직원은 참여자로 보여주지 않는다. $employeeIds가 null이면 전체 직원이다.
             AND ($employeeIds IS NULL OR employee.employeeId IN $employeeIds)
           WITH employee, employee.employeeId AS employeeId,
                collect(coalesce(participation.roles, [])) AS roleLists
           ORDER BY employeeId
           RETURN {
               employeeId: employeeId,
               name: employee.name,
               roleIds: reduce(found = [], roles IN roleLists | found + [role IN roles WHERE NOT role IN found])
           } AS participant
       } AS participants
ORDER BY projectId
