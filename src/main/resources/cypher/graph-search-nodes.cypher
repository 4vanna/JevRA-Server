// 검색 결과의 노드와 그 노드끼리의 관계만 돌려준다. 더 펼치는 것은 노드 이웃 확장 API가 한다.
CALL {
    MATCH (employee)
    WHERE (employee:Employee OR employee:DemoEmployee OR employee:SampleEmployee)
      AND toString(coalesce(employee.employeeId, employee.id)) IN $employeeIds
    RETURN employee AS root, 'EMPLOYEE' AS rootType,
           toString(coalesce(employee.employeeId, employee.id)) AS rootKey
    UNION ALL
    MATCH (project)
    WHERE (project:Project OR project:DemoProject OR project:SampleProject)
      AND toString(coalesce(project.projectId, project.id)) IN $projectIds
    RETURN project AS root, 'PROJECT' AS rootType,
           toString(coalesce(project.projectId, project.id)) AS rootKey
}
RETURN {id: rootType + ':' + rootKey,
        type: rootType,
        label: coalesce(root.name, rootKey),
        properties: properties(root)} AS node,
       COLLECT {
           MATCH (root)-[relationship]->(other)
           WITH type(relationship) AS relationshipType,
                CASE
                    WHEN other:Employee OR other:DemoEmployee OR other:SampleEmployee
                        THEN 'EMPLOYEE:' + toString(coalesce(other.employeeId, other.id))
                    WHEN other:Project OR other:DemoProject OR other:SampleProject
                        THEN 'PROJECT:' + toString(coalesce(other.projectId, other.id))
                END AS target
           WHERE target IN [id IN $employeeIds | 'EMPLOYEE:' + id] + [id IN $projectIds | 'PROJECT:' + id]
           WITH DISTINCT relationshipType, target
           ORDER BY relationshipType, target
           RETURN {relationshipType: relationshipType, target: target} AS edge
       } AS edges
