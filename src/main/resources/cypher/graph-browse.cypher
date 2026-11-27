MATCH (source)-[relationship]->(target)
WITH source, relationship, target,
     CASE
         WHEN source:Employee OR source:DemoEmployee OR source:SampleEmployee THEN 'Employee'
         WHEN source:Project OR source:DemoProject OR source:SampleProject THEN 'Project'
         WHEN source:Skill OR source:DemoSkill OR source:SampleSkill THEN 'Skill'
         WHEN source:Client OR source:DemoClient OR source:SampleClient OR source:DemoCompany THEN 'Client'
         ELSE head(labels(source))
     END AS sourceType,
     CASE
         WHEN target:Employee OR target:DemoEmployee OR target:SampleEmployee THEN 'Employee'
         WHEN target:Project OR target:DemoProject OR target:SampleProject THEN 'Project'
         WHEN target:Skill OR target:DemoSkill OR target:SampleSkill THEN 'Skill'
         WHEN target:Client OR target:DemoClient OR target:SampleClient OR target:DemoCompany THEN 'Client'
         ELSE head(labels(target))
     END AS targetType,
     toString(coalesce(source.employeeId, source.projectId, source.skillId, source.clientId,
                       source.companyId, source.standardId, source.id, elementId(source))) AS sourceKey,
     toString(coalesce(target.employeeId, target.projectId, target.skillId, target.clientId,
                       target.companyId, target.standardId, target.id, elementId(target))) AS targetKey
WHERE $nodeId = ''
   OR $nodeId IN [sourceKey, sourceType + ':' + sourceKey, targetKey, targetType + ':' + targetKey]
RETURN {id: sourceType + ':' + sourceKey, type: sourceType,
        label: coalesce(source.name, source.title, sourceKey)} AS source,
       {id: targetType + ':' + targetKey, type: targetType,
        label: coalesce(target.name, target.title, targetKey)} AS target,
       type(relationship) AS relationshipType,
       startNode(relationship) = source AS outgoing
LIMIT $limit
