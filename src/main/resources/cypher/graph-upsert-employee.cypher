// 직무·직무등급·스킬셋은 노드 없이 직원 속성으로 둔다 (employee-search.cypher의 검색 조건).
// 목록을 통째로 덮어써서 재적재 때 빠진 값이 남지 않게 한다.
MERGE (employee:Employee {employeeId: $employeeId})
SET employee.name = $name,
    employee.careerYears = $careerYears,
    employee.jobIds = $jobIds,
    employee.jobGradeIds = $jobGradeIds,
    employee.skillsetIds = $skillsetIds
