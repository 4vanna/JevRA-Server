MATCH (employee:Employee {employeeId: $employeeId})
UNWIND $rows AS row
MERGE (project:Project {projectId: row.projectId})
SET project.name = row.projectName,
    project.businessType = row.businessType,
    project.projectYear = row.projectYear,
    project.isInternal = row.internal,
    project.domainIds = row.domainIds
// 같은 프로젝트라도 원문 행이 다르면 별개의 참여다.
MERGE (employee)-[participation:PARTICIPATED_IN {sourceRowId: row.sourceRowId}]->(project)
SET participation.roles = row.roleIds,
    participation.skillIds = row.skillIds,
    participation.startDate = row.startDate,
    participation.endDate = row.endDate,
    participation.ongoing = row.ongoing,
    participation.durationMonths = row.durationMonths,
    participation.source = row.source,
    participation.confidence = row.confidence
