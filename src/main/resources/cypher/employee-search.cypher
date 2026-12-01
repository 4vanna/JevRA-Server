MATCH (employee)
WHERE (employee:Employee OR employee:DemoEmployee OR employee:SampleEmployee)
  AND coalesce(employee.employeeId, employee.id) IS NOT NULL
  AND ($minCareerYears IS NULL
       OR coalesce(employee.careerYears, employee.totalYears, employee.profileCareerTotalYears, 0) >= $minCareerYears)
  AND (
      size($skillIds) = 0
      OR ($skillMatch = 'all' AND all(skillId IN $skillIds WHERE
          EXISTS {
              MATCH (employee)-[:HAS_SKILL]->(skill)
              WHERE toString(coalesce(skill.skillId, skill.id)) = skillId
          }
          OR EXISTS {
              MATCH (employee)-[participation:PARTICIPATED_IN]->()
              WHERE skillId IN coalesce(participation.skillIds, [])
          }))
      OR ($skillMatch = 'any' AND any(skillId IN $skillIds WHERE
          EXISTS {
              MATCH (employee)-[:HAS_SKILL]->(skill)
              WHERE toString(coalesce(skill.skillId, skill.id)) = skillId
          }
          OR EXISTS {
              MATCH (employee)-[participation:PARTICIPATED_IN]->()
              WHERE skillId IN coalesce(participation.skillIds, [])
          }))
  )
  AND (
      size($memberSkillIds) = 0
      OR ($skillMatch = 'all' AND all(memberSkillId IN $memberSkillIds WHERE EXISTS {
          MATCH (employee)-[:HAS_SKILL]->(skill)
          WHERE toString(coalesce(skill.memberSkillId, skill.id)) = memberSkillId
      }))
      OR ($skillMatch = 'any' AND any(memberSkillId IN $memberSkillIds WHERE EXISTS {
          MATCH (employee)-[:HAS_SKILL]->(skill)
          WHERE toString(coalesce(skill.memberSkillId, skill.id)) = memberSkillId
      }))
  )
  AND all(certificationId IN $certificationIds
          WHERE certificationId IN coalesce(employee.certificationIds, []))
  AND all(jobId IN $jobIds WHERE jobId IN coalesce(employee.jobIds, []))
  AND all(skillsetId IN $skillsetIds WHERE skillsetId IN coalesce(employee.skillsetIds, []))
  AND all(jobGradeId IN $jobGradeIds WHERE jobGradeId IN coalesce(employee.jobGradeIds, []))
  AND all(teamId IN $teamIds WHERE teamId IN coalesce(employee.teamIds, []))
  AND (
      (size($roleIds) = 0 AND size($domainIds) = 0 AND size($clientIds) = 0
       AND size($projectIds) = 0 AND $periodFrom IS NULL AND $periodTo IS NULL)
      OR EXISTS {
          MATCH (employee)-[participation:PARTICIPATED_IN]->(project)
          WHERE (project:Project OR project:DemoProject OR project:SampleProject)
            AND (size($roleIds) = 0
                 OR any(roleId IN $roleIds
                        WHERE roleId IN coalesce(participation.roles, [])))
            AND (size($domainIds) = 0
                 OR any(domainId IN coalesce(project.domainIds, [project.domainId])
                        WHERE toString(domainId) IN $domainIds))
            AND (size($projectIds) = 0
                 OR toString(coalesce(project.projectId, project.id)) IN $projectIds)
            // 날짜를 모르는 참여는 기간 검색에서 제외한다. 진행 중이면 끝나지 않은 것으로 본다.
            // 종료일을 몰라도 기간 시작 이후에 시작했으면 기간과 겹치는 것이 확실하다.
            AND (($periodFrom IS NULL AND $periodTo IS NULL) OR participation.startDate IS NOT NULL)
            AND ($periodFrom IS NULL
                 OR participation.ongoing
                 OR substring(toString(participation.startDate), 0, 7) >= $periodFrom
                 OR substring(toString(participation.endDate), 0, 7) >= $periodFrom)
            AND ($periodTo IS NULL
                 OR substring(toString(participation.startDate), 0, 7) <= $periodTo)
            AND (size($clientIds) = 0 OR EXISTS {
                MATCH (project)-[:FOR_CLIENT]->(client)
                WHERE toString(coalesce(client.clientId, client.companyId, client.id)) IN $clientIds
            })
      }
  )
RETURN toString(coalesce(employee.employeeId, employee.id)) AS employeeId,
       employee.name AS name,
       coalesce(employee.careerYears, employee.totalYears, employee.profileCareerTotalYears) AS careerYears
// DESC는 null을 맨 앞에 두므로 경력을 모르는 직원은 뒤로 보낸다.
ORDER BY coalesce(careerYears, -1) DESC, employeeId
LIMIT $limit

