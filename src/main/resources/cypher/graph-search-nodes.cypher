// 검색 결과의 노드와 그 노드끼리의 관계만 돌려준다. 더 펼치는 것은 노드 이웃 확장 API가 한다.
CALL {
    MATCH (employee:Employee)
    WHERE employee.employeeId IN $employeeIds
    RETURN employee AS root, 'EMPLOYEE' AS rootType,
           employee.employeeId AS rootKey
    UNION ALL
    MATCH (project:Project)
    WHERE project.projectId IN $projectIds
    RETURN project AS root, 'PROJECT' AS rootType,
           project.projectId AS rootKey
}
RETURN {id: rootType + ':' + rootKey,
        type: rootType,
        label: coalesce(root.name, rootKey),
        properties: properties(root)} AS node,
       COLLECT {
           MATCH (root)-[relationship]->(other)
           WITH type(relationship) AS relationshipType,
                CASE
                    WHEN other:Employee THEN 'EMPLOYEE:' + other.employeeId
                    WHEN other:Project THEN 'PROJECT:' + other.projectId
                END AS target
           WHERE target IN [id IN $employeeIds | 'EMPLOYEE:' + id] + [id IN $projectIds | 'PROJECT:' + id]
           WITH DISTINCT relationshipType, target
           ORDER BY relationshipType, target
           RETURN {relationshipType: relationshipType, target: target} AS edge
       } AS edges
