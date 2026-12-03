MATCH (node)
WITH node,
     CASE
         WHEN node:Employee THEN 'EMPLOYEE'
         WHEN node:Project THEN 'PROJECT'
         WHEN node:Skill THEN 'SKILL'
         WHEN node:Client THEN 'CLIENT'
         ELSE head(labels(node))
     END AS nodeType,
     coalesce(node.employeeId, node.projectId, node.skillId, node.clientId, elementId(node)) AS nodeKey
WHERE $nodeId IN [nodeKey, nodeType + ':' + nodeKey]
WITH node, nodeType, nodeKey LIMIT 1
CALL {
    WITH node
    OPTIONAL MATCH (node)--(neighbor)
    WITH DISTINCT neighbor
    WHERE neighbor IS NOT NULL
      // 조회 범위 밖 직원은 세지 않는다. $employeeIds가 null이면 전체 직원이다.
      AND ($employeeIds IS NULL
           OR NOT (neighbor:Employee OR neighbor:DemoEmployee OR neighbor:SampleEmployee)
           OR toString(coalesce(neighbor.employeeId, neighbor.id)) IN $employeeIds)
    WITH CASE
             WHEN neighbor:Employee THEN 'EMPLOYEE'
             WHEN neighbor:Project THEN 'PROJECT'
             WHEN neighbor:Skill THEN 'SKILL'
             WHEN neighbor:Client THEN 'CLIENT'
             ELSE head(labels(neighbor))
         END AS neighborType, count(*) AS neighborCount
    RETURN collect({type: neighborType, count: neighborCount}) AS neighborCounts
}
RETURN {id: nodeType + ':' + nodeKey, type: nodeType, label: coalesce(node.name, nodeKey),
        properties: properties(node)} AS node,
       neighborCounts
