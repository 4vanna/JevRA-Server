MATCH (node)
WITH node,
     CASE
         WHEN node:Employee OR node:DemoEmployee OR node:SampleEmployee THEN 'Employee'
         WHEN node:Project OR node:DemoProject OR node:SampleProject THEN 'Project'
         WHEN node:Skill OR node:DemoSkill OR node:SampleSkill THEN 'Skill'
         WHEN node:Client OR node:DemoClient OR node:SampleClient OR node:DemoCompany THEN 'Client'
         ELSE head(labels(node))
     END AS nodeType,
     toString(coalesce(node.employeeId, node.projectId, node.skillId, node.clientId,
                       node.companyId, node.standardId, node.id, elementId(node))) AS nodeKey
WHERE $nodeId IN [nodeKey, nodeType + ':' + nodeKey]
WITH node, nodeType, nodeKey LIMIT 1
CALL {
    WITH node
    OPTIONAL MATCH (node)-[relationship]-(neighbor)
    WITH node, relationship, neighbor,
         CASE
             WHEN neighbor:Employee OR neighbor:DemoEmployee OR neighbor:SampleEmployee THEN 'Employee'
             WHEN neighbor:Project OR neighbor:DemoProject OR neighbor:SampleProject THEN 'Project'
             WHEN neighbor:Skill OR neighbor:DemoSkill OR neighbor:SampleSkill THEN 'Skill'
             WHEN neighbor:Client OR neighbor:DemoClient OR neighbor:SampleClient OR neighbor:DemoCompany THEN 'Client'
             ELSE head(labels(neighbor))
         END AS neighborType,
         toString(coalesce(neighbor.employeeId, neighbor.projectId, neighbor.skillId, neighbor.clientId,
                           neighbor.companyId, neighbor.standardId, neighbor.id, elementId(neighbor))) AS neighborKey
    WHERE neighbor IS NOT NULL
    RETURN collect({
        node: {id: neighborType + ':' + neighborKey, type: neighborType,
               label: coalesce(neighbor.name, neighbor.title, neighborKey)},
        relationshipType: type(relationship),
        outgoing: startNode(relationship) = node
    })[0..$limit] AS connections
}
RETURN {id: nodeType + ':' + nodeKey, type: nodeType,
        label: coalesce(node.name, node.title, nodeKey)} AS node,
       properties(node) AS properties,
       connections
