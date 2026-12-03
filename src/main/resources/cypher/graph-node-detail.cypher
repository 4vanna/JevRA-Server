MATCH (node)
WITH node,
     CASE
         WHEN node:Employee OR node:DemoEmployee OR node:SampleEmployee THEN 'EMPLOYEE'
         WHEN node:Project OR node:DemoProject OR node:SampleProject THEN 'PROJECT'
         WHEN node:Skill OR node:DemoSkill OR node:SampleSkill THEN 'SKILL'
         WHEN node:Client OR node:DemoClient OR node:SampleClient OR node:DemoCompany THEN 'CLIENT'
         ELSE head(labels(node))
     END AS nodeType,
     toString(coalesce(node.employeeId, node.projectId, node.skillId, node.clientId,
                       node.companyId, node.standardId, node.id, elementId(node))) AS nodeKey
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
             WHEN neighbor:Employee OR neighbor:DemoEmployee OR neighbor:SampleEmployee THEN 'EMPLOYEE'
             WHEN neighbor:Project OR neighbor:DemoProject OR neighbor:SampleProject THEN 'PROJECT'
             WHEN neighbor:Skill OR neighbor:DemoSkill OR neighbor:SampleSkill THEN 'SKILL'
             WHEN neighbor:Client OR neighbor:DemoClient OR neighbor:SampleClient OR neighbor:DemoCompany THEN 'CLIENT'
             ELSE head(labels(neighbor))
         END AS neighborType, count(*) AS neighborCount
    RETURN collect({type: neighborType, count: neighborCount}) AS neighborCounts
}
RETURN {id: nodeType + ':' + nodeKey, type: nodeType, label: coalesce(node.name, node.title, nodeKey),
        properties: properties(node)} AS node,
       neighborCounts
