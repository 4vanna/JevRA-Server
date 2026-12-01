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
CALL {
    WITH root
    OPTIONAL MATCH (root)-[relationship:HAS_SKILL|PARTICIPATED_IN|FOR_CLIENT|WORKED_WITH]-(neighbor)
    WITH root, neighbor, relationship,
         CASE
             WHEN neighbor:Employee OR neighbor:DemoEmployee OR neighbor:SampleEmployee THEN 'EMPLOYEE'
             WHEN neighbor:Project OR neighbor:DemoProject OR neighbor:SampleProject THEN 'PROJECT'
             WHEN neighbor:Skill OR neighbor:DemoSkill OR neighbor:SampleSkill THEN 'SKILL'
             WHEN neighbor:Client OR neighbor:DemoClient OR neighbor:SampleClient OR neighbor:DemoCompany THEN 'CLIENT'
         END AS neighborType,
         CASE
             WHEN neighbor:Employee OR neighbor:DemoEmployee OR neighbor:SampleEmployee
                 THEN toString(coalesce(neighbor.employeeId, neighbor.id))
             WHEN neighbor:Project OR neighbor:DemoProject OR neighbor:SampleProject
                 THEN toString(coalesce(neighbor.projectId, neighbor.id))
             WHEN neighbor:Skill OR neighbor:DemoSkill OR neighbor:SampleSkill
                 THEN toString(coalesce(neighbor.skillId, neighbor.id))
             WHEN neighbor:Client OR neighbor:DemoClient OR neighbor:SampleClient OR neighbor:DemoCompany
                 THEN toString(coalesce(neighbor.clientId, neighbor.companyId, neighbor.id))
         END AS neighborKey
    WITH root, neighbor, relationship, neighborType, neighborKey
    WHERE neighborType IS NOT NULL AND neighborKey IS NOT NULL
    RETURN DISTINCT
           {id: neighborType + ':' + neighborKey,
            type: neighborType,
            label: coalesce(neighbor.name, neighborKey),
            properties: properties(neighbor)} AS neighbor,
           type(relationship) AS relationshipType,
           startNode(relationship) = root AS outgoing
    // 노드 수가 제한되므로 프로젝트·고객사를 기술보다 먼저 보여준다.
    ORDER BY CASE relationshipType WHEN 'PARTICIPATED_IN' THEN 0 WHEN 'FOR_CLIENT' THEN 1 WHEN 'HAS_SKILL' THEN 2 ELSE 3 END,
             neighbor.id, outgoing
    LIMIT $graphLimit
}
RETURN {id: rootType + ':' + rootKey,
        type: rootType,
        label: coalesce(root.name, rootKey),
        properties: properties(root)} AS root,
       neighbor, relationshipType, outgoing
ORDER BY CASE relationshipType WHEN 'PARTICIPATED_IN' THEN 0 WHEN 'FOR_CLIENT' THEN 1 WHEN 'HAS_SKILL' THEN 2 ELSE 3 END,
         root.id, neighbor.id, outgoing

