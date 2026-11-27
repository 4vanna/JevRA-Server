MATCH (project)
WHERE (project:Project OR project:DemoProject OR project:SampleProject)
  AND toString(coalesce(project.projectId, project.id)) = $projectId
RETURN toString(coalesce(project.projectId, project.id)) AS projectId,
       project.name AS name,
       // 도메인은 프로젝트 속성 리스트(domainIds). 데모 데이터의 단일 domainId도 읽는다.
       [domainId IN coalesce(project.domainIds, [project.domainId]) WHERE domainId IS NOT NULL
        | toString(domainId)] AS domainIds,
       // 프로젝트→기술 관계는 그래프에 없다(Confluence 관계 정의). 참여 관계에 기록된 기술로 대신한다.
       COLLECT {
           MATCH ()-[participation:PARTICIPATED_IN]->(project)
           UNWIND coalesce(participation.skillIds, []) AS usedSkillId
           OPTIONAL MATCH (skill)
           WHERE (skill:Skill OR skill:DemoSkill OR skill:SampleSkill)
             AND toString(coalesce(skill.skillId, skill.id)) = toString(usedSkillId)
           RETURN DISTINCT {skillId: toString(usedSkillId), name: skill.name} AS skillInfo
           ORDER BY skillInfo.skillId
           LIMIT 50
       } AS requiredSkills,
       COLLECT {
           MATCH (employee)-[participation:PARTICIPATED_IN]->(project)
           RETURN DISTINCT {
               employeeId: toString(coalesce(employee.employeeId, employee.id)),
               name: employee.name,
               roleIds: coalesce(participation.roles, [])
           } AS participant
           ORDER BY participant.employeeId
           LIMIT 50
       } AS participants

