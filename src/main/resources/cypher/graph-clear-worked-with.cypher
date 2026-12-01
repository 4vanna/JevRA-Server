// employeeId가 null이면 전체, 있으면 그 직원의 함께 일함만 지운다.
MATCH (a:Employee)-[workedWith:WORKED_WITH]->(b:Employee)
WHERE $employeeId IS NULL OR $employeeId IN [a.employeeId, b.employeeId]
DELETE workedWith
