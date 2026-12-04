// 직무·직무등급·스킬셋·자격증·현재 팀은 노드 없이 직원 속성으로 둔다 (employee-search.cypher의 검색 조건).
// 목록을 통째로 덮어써서 재적재 때 빠진 값이 남지 않게 한다.
// 스킬셋별 숙련도는 속성에 객체 목록을 둘 수 없어 같은 순서의 목록 다섯 개로 나눠 둔다 (성장 점검).
// 목록에는 null을 넣을 수 없어 모르는 직무 경력은 -1, 모르는 직무·직무등급은 빈 문자열로 둔다.
MERGE (employee:Employee {employeeId: $employeeId})
SET employee.name = $name,
    employee.careerYears = $careerYears,
    employee.jobIds = $jobIds,
    employee.jobGradeIds = $jobGradeIds,
    employee.skillsetIds = $skillsetIds,
    employee.certificationIds = $certificationIds,
    employee.teamIds = $teamIds,
    employee.levelSkillsetIds = [row IN $skillsetLevels | row.skillsetId],
    employee.levelJobIds = [row IN $skillsetLevels | coalesce(row.jobId, '')],
    employee.skillsetLevels = [row IN $skillsetLevels | row.level],
    employee.skillsetCareerMonths = [row IN $skillsetLevels | coalesce(row.careerMonths, -1)],
    employee.levelJobGradeIds = [row IN $skillsetLevels | coalesce(row.jobGradeId, '')]
