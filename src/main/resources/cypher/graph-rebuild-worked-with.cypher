// employeeId가 null이면 전체, 있으면 그 직원이 포함된 쌍만 만든다.
MATCH (a:Employee)-[first:PARTICIPATED_IN]->(project:Project)<-[second:PARTICIPATED_IN]-(b:Employee)
WHERE a.employeeId < b.employeeId
  AND ($employeeId IS NULL OR $employeeId IN [a.employeeId, b.employeeId])
  // 기간을 알 수 없는 참여는 제외한다.
  AND first.startDate IS NOT NULL AND (first.endDate IS NOT NULL OR first.ongoing)
  AND second.startDate IS NOT NULL AND (second.endDate IS NOT NULL OR second.ongoing)
WITH a, b, project,
     date(first.startDate) AS firstStart, date(coalesce(first.endDate, $loadDate)) AS firstEnd,
     date(second.startDate) AS secondStart, date(coalesce(second.endDate, $loadDate)) AS secondEnd
WITH a, b, project,
     CASE WHEN firstStart > secondStart THEN firstStart ELSE secondStart END AS overlapStart,
     CASE WHEN firstEnd < secondEnd THEN firstEnd ELSE secondEnd END AS overlapEnd
// 시작일과 종료일을 모두 포함해 센다.
WITH a, b, project, overlapStart, overlapEnd,
     duration.inDays(overlapStart, overlapEnd).days + 1 AS overlapDays
WHERE overlapDays >= 30
WITH a, b, collect(DISTINCT project.projectId) AS projectIds,
     min(overlapStart) AS startDate, max(overlapEnd) AS endDate, max(overlapDays) AS maxOverlapDays
MERGE (a)-[workedWith:WORKED_WITH]->(b)
SET workedWith.projectIds = projectIds,
    workedWith.startDate = toString(startDate),
    workedWith.endDate = toString(endDate),
    workedWith.maxOverlapDays = maxOverlapDays
