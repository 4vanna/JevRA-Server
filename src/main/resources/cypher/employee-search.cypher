MATCH (employee:Employee)
WHERE employee.employeeId IS NOT NULL
  // 조회 범위 (단기 지원: 팀장의 현재 팀원). null이면 전체 직원이다.
  AND ($employeeIds IS NULL OR employee.employeeId IN $employeeIds)
  AND ($minCareerYears IS NULL
       OR coalesce(employee.careerYears, 0) >= $minCareerYears)
  // 경력 상한은 미만 기준이다. 경력을 모르면(null) 상한 조건을 통과시키지 않는다.
  AND ($maxCareerYears IS NULL
       OR (employee.careerYears IS NOT NULL AND employee.careerYears < $maxCareerYears))
  // AI는 같은 기술을 skillIds(프로젝트 기술)와 memberSkillIds(보유기술)에 함께 넣는다. 둘 중 하나만 있어도 그 기술이 있는 것이다.
  AND (
      size($skillIds) = 0
      OR ($skillMatch = 'all' AND all(skillId IN $skillIds WHERE
          EXISTS {
              MATCH (employee)-[:HAS_SKILL]->(skill)
              WHERE skill.skillId = skillId
          }
          OR EXISTS {
              MATCH (employee)-[participation:PARTICIPATED_IN]->()
              WHERE skillId IN coalesce(participation.skillIds, [])
          }
          OR EXISTS {
              MATCH (employee)-[:HAS_SKILL]->(memberSkill)
              WHERE memberSkill.memberSkillId IN $memberSkillIds
                // 기술이 여러 개면 이름이 같은 보유기술만 그 기술로 본다. (AI처럼 이름 끝 Framework는 뗀다)
                AND (size($skillIds) = 1 OR EXISTS {
                    MATCH (projectSkill:Skill {skillId: skillId})
                    WHERE replace(replace(replace(toLower(projectSkill.name), ' ', ''), 'frameworks', ''), 'framework', '')
                        = replace(replace(replace(toLower(memberSkill.name), ' ', ''), 'frameworks', ''), 'framework', '')
                })
          }))
      OR ($skillMatch = 'any' AND (any(skillId IN $skillIds WHERE
          EXISTS {
              MATCH (employee)-[:HAS_SKILL]->(skill)
              WHERE skill.skillId = skillId
          }
          OR EXISTS {
              MATCH (employee)-[participation:PARTICIPATED_IN]->()
              WHERE skillId IN coalesce(participation.skillIds, [])
          })
          OR EXISTS {
              MATCH (employee)-[:HAS_SKILL]->(memberSkill)
              WHERE memberSkill.memberSkillId IN $memberSkillIds
          }))
  )
  // 보유기술만 물은 경우
  AND (
      size($skillIds) > 0
      OR size($memberSkillIds) = 0
      OR ($skillMatch = 'all' AND all(memberSkillId IN $memberSkillIds WHERE EXISTS {
          MATCH (employee)-[:HAS_SKILL]->(skill)
          WHERE skill.memberSkillId = memberSkillId
      }))
      OR ($skillMatch = 'any' AND any(memberSkillId IN $memberSkillIds WHERE EXISTS {
          MATCH (employee)-[:HAS_SKILL]->(skill)
          WHERE skill.memberSkillId = memberSkillId
      }))
  )
  // 모호한 기술 묶음(personSkills): 묶음마다 그중 하나라도 참여에서 썼거나 보유기술로 가졌으면 통과한다.
  AND (
      size($personSkills) = 0
      OR all(skillGroup IN $personSkills WHERE
          EXISTS {
              MATCH (employee)-[:HAS_SKILL]->(skill)
              WHERE skill.skillId IN skillGroup OR skill.memberSkillId IN skillGroup
          }
          OR EXISTS {
              MATCH (employee)-[participation:PARTICIPATED_IN]->()
              WHERE any(skillId IN skillGroup WHERE skillId IN coalesce(participation.skillIds, []))
          }
          OR EXISTS {
              MATCH (employee)-[:HAS_SKILL]->(memberSkill)
              WHERE memberSkill.memberSkillId IS NOT NULL
                AND EXISTS {
                    MATCH (projectSkill:Skill)
                    WHERE projectSkill.skillId IN skillGroup
                      AND replace(replace(replace(toLower(projectSkill.name), ' ', ''), 'frameworks', ''), 'framework', '')
                        = replace(replace(replace(toLower(memberSkill.name), ' ', ''), 'frameworks', ''), 'framework', '')
                }
          })
  )
  // 실제 이름이 적재되기 전까지 이름에는 구성원 ID가 들어 있다.
  AND ($employeeName IS NULL
       OR employee.name = $employeeName
       OR employee.employeeId = $employeeName)
  // 투입 일정이 없어 참여 기록으로 추정한다. 그 달에도 참여 중이면 투입할 수 없다고 본다.
  AND ($availableBy IS NULL OR NOT EXISTS {
      MATCH (employee)-[participation:PARTICIPATED_IN]->()
      WHERE (participation.startDate IS NULL OR substring(toString(participation.startDate), 0, 7) <= $availableBy)
        AND (participation.ongoing OR substring(toString(participation.endDate), 0, 7) >= $availableBy)
  })
  AND all(certificationId IN $certificationIds
          WHERE certificationId IN coalesce(employee.certificationIds, []))
  AND all(jobId IN $jobIds WHERE jobId IN coalesce(employee.jobIds, []))
  AND all(skillsetId IN $skillsetIds WHERE skillsetId IN coalesce(employee.skillsetIds, []))
  AND all(jobGradeId IN $jobGradeIds WHERE jobGradeId IN coalesce(employee.jobGradeIds, []))
  AND all(teamId IN $teamIds WHERE teamId IN coalesce(employee.teamIds, []))
  AND (
      (size($roleIds) = 0 AND size($domainIds) = 0 AND size($clientIds) = 0
       AND size($projectIds) = 0 AND $periodFrom IS NULL AND $periodTo IS NULL
       AND $endedBefore IS NULL AND $ongoingAt IS NULL)
      OR EXISTS {
          MATCH (employee)-[participation:PARTICIPATED_IN]->(project:Project)
          WHERE (size($roleIds) = 0
                 OR any(roleId IN $roleIds
                        WHERE roleId IN coalesce(participation.roles, [])))
            AND (size($domainIds) = 0
                 OR any(domainId IN coalesce(project.domainIds, [])
                        WHERE toString(domainId) IN $domainIds))
            AND (size($projectIds) = 0
                 OR project.projectId IN $projectIds)
            // 프로젝트 조건이 함께 있으면 기술도 같은 참여에서 썼어야 한다.
            AND (size($skillIds) = 0
                 OR ($skillMatch = 'all' AND all(skillId IN $skillIds
                        WHERE skillId IN coalesce(participation.skillIds, [])))
                 OR ($skillMatch = 'any' AND any(skillId IN $skillIds
                        WHERE skillId IN coalesce(participation.skillIds, []))))
            AND (size($personSkills) = 0
                 OR all(skillGroup IN $personSkills
                        WHERE any(skillId IN skillGroup
                                  WHERE skillId IN coalesce(participation.skillIds, []))))
            // 날짜를 모르는 참여는 기간 검색에서 제외한다. 진행 중이면 끝나지 않은 것으로 본다.
            // 종료일을 몰라도 기간 시작 이후에 시작했으면 기간과 겹치는 것이 확실하다.
            AND (($periodFrom IS NULL AND $periodTo IS NULL) OR participation.startDate IS NOT NULL)
            AND ($periodFrom IS NULL
                 OR participation.ongoing
                 OR substring(toString(participation.startDate), 0, 7) >= $periodFrom
                 OR substring(toString(participation.endDate), 0, 7) >= $periodFrom)
            AND ($periodTo IS NULL
                 OR substring(toString(participation.startDate), 0, 7) <= $periodTo)
            // 끝난 프로젝트: 종료일이 지난 참여만 본다. 종료일을 모르면 끝났는지 알 수 없어 제외한다.
            AND ($endedBefore IS NULL
                 OR (NOT coalesce(participation.ongoing, false)
                     AND substring(toString(participation.endDate), 0, 10) < $endedBefore))
            // 진행 중 프로젝트: ongoing이거나, 종료일이 오늘 이상이고 시작일이 오늘 이하(또는 미상)인 참여만 본다.
            AND ($ongoingAt IS NULL
                 OR coalesce(participation.ongoing, false)
                 OR (participation.endDate IS NOT NULL
                     AND substring(toString(participation.endDate), 0, 10) >= $ongoingAt
                     AND (participation.startDate IS NULL
                          OR substring(toString(participation.startDate), 0, 10) <= $ongoingAt)))
            AND (size($clientIds) = 0 OR EXISTS {
                MATCH (project)-[:FOR_CLIENT]->(client)
                WHERE client.clientId IN $clientIds
            })
      }
  )
RETURN employee.employeeId AS employeeId,
       employee.name AS name,
       employee.careerYears AS careerYears
// DESC는 null을 맨 앞에 두므로 경력을 모르는 직원은 뒤로 보낸다.
ORDER BY coalesce(careerYears, -1) DESC, employeeId
LIMIT $limit

