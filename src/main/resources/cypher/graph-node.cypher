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
RETURN {id: nodeType + ':' + nodeKey, type: nodeType, label: coalesce(node.name, node.title, nodeKey),
        properties: properties(node)} AS node
