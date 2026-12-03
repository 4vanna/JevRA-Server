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
    OPTIONAL MATCH (node)-[relationship]-(neighbor)
    WHERE size($types) = 0 OR type(relationship) IN $types
    WITH node, relationship, neighbor,
         CASE
             WHEN neighbor:Employee OR neighbor:DemoEmployee OR neighbor:SampleEmployee THEN 'EMPLOYEE'
             WHEN neighbor:Project OR neighbor:DemoProject OR neighbor:SampleProject THEN 'PROJECT'
             WHEN neighbor:Skill OR neighbor:DemoSkill OR neighbor:SampleSkill THEN 'SKILL'
             WHEN neighbor:Client OR neighbor:DemoClient OR neighbor:SampleClient OR neighbor:DemoCompany THEN 'CLIENT'
             ELSE head(labels(neighbor))
         END AS neighborType,
         toString(coalesce(neighbor.employeeId, neighbor.projectId, neighbor.skillId, neighbor.clientId,
                           neighbor.companyId, neighbor.standardId, neighbor.id, elementId(neighbor))) AS neighborKey
    WHERE neighbor IS NOT NULL
      // 조회 범위 밖 직원은 보여주지도 세지도 않는다. $employeeIds가 null이면 전체 직원이다.
      AND (neighborType <> 'EMPLOYEE' OR $employeeIds IS NULL OR neighborKey IN $employeeIds)
    // 같은 프로젝트에 여러 번 참여해도 한 번만 보여준다.
    WITH neighbor, neighborType, neighborKey,
         type(relationship) AS relationshipType, startNode(relationship) = node AS outgoing,
         max(coalesce(relationship.ongoing, false)) AS ongoing,
         max(coalesce(toString(relationship.startDate), '')) AS startDate
    // 노드 수가 제한되므로 프로젝트·고객사를 먼저, 그 안에서 진행 중이거나 최근인 것을 먼저 보여준다.
    ORDER BY CASE relationshipType WHEN 'PARTICIPATED_IN' THEN 0 WHEN 'FOR_CLIENT' THEN 1 WHEN 'HAS_SKILL' THEN 2 ELSE 3 END,
             ongoing DESC, startDate DESC, neighborType + ':' + neighborKey
    // 이번에 돌려줄 것만 속성을 읽는다.
    WITH collect({neighbor: neighbor, type: neighborType, key: neighborKey,
                  relationshipType: relationshipType, outgoing: outgoing}) AS found
    RETURN [item IN found[$offset..$offset + $limit] | {
               node: {id: item.type + ':' + item.key, type: item.type,
                      label: coalesce(item.neighbor.name, item.neighbor.title, item.key),
                      properties: properties(item.neighbor)},
               relationshipType: item.relationshipType,
               outgoing: item.outgoing
           }] AS connections, size(found) AS total
}
RETURN {id: nodeType + ':' + nodeKey, type: nodeType,
        label: coalesce(node.name, node.title, nodeKey)} AS node,
       connections, total
