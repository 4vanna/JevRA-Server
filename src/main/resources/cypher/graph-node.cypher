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
RETURN {id: nodeType + ':' + nodeKey, type: nodeType, label: coalesce(node.name, nodeKey),
        properties: properties(node)} AS node
