MATCH (source)-[relationship]->(target)
WITH source, relationship, target,
     CASE
             WHEN source:Employee THEN 'EMPLOYEE'
             WHEN source:Project THEN 'PROJECT'
             WHEN source:Skill THEN 'SKILL'
             WHEN source:Client THEN 'CLIENT'
             ELSE head(labels(source))
         END AS sourceType,
     CASE
             WHEN target:Employee THEN 'EMPLOYEE'
             WHEN target:Project THEN 'PROJECT'
             WHEN target:Skill THEN 'SKILL'
             WHEN target:Client THEN 'CLIENT'
             ELSE head(labels(target))
         END AS targetType,
     coalesce(source.employeeId, source.projectId, source.skillId, source.clientId, elementId(source)) AS sourceKey,
     coalesce(target.employeeId, target.projectId, target.skillId, target.clientId, elementId(target)) AS targetKey
WITH source, relationship, target, sourceType, targetType, sourceKey, targetKey,
     sourceType + ':' + sourceKey AS sourceId, targetType + ':' + targetKey AS targetId
// 이미 보여주는 노드($nodeIds)에서 이어지는 것만 읽는다. 비어 있으면 전체에서 읽는다.
WHERE (size($nodeIds) = 0 OR sourceId IN $nodeIds OR targetId IN $nodeIds)
  // 조회 범위 밖 직원은 노드로도 관계 끝으로도 보여주지 않는다. $employeeIds가 null이면 전체 직원이다.
  AND (sourceType <> 'EMPLOYEE' OR $employeeIds IS NULL OR sourceKey IN $employeeIds)
  AND (targetType <> 'EMPLOYEE' OR $employeeIds IS NULL OR targetKey IN $employeeIds)
  AND (size($nodeTypes) = 0
       OR ((sourceId IN $nodeIds OR sourceType IN $nodeTypes) AND (targetId IN $nodeIds OR targetType IN $nodeTypes)))
WITH DISTINCT source, target, sourceType, targetType, sourceKey, targetKey, sourceId, targetId,
              type(relationship) AS relationshipType
// 노드 수가 제한되므로 이미 보여주는 노드끼리의 관계, 그다음 프로젝트·고객사를 기술보다 먼저 보여준다.
ORDER BY sourceId IN $nodeIds AND targetId IN $nodeIds DESC,
         CASE relationshipType WHEN 'PARTICIPATED_IN' THEN 0 WHEN 'FOR_CLIENT' THEN 1 WHEN 'HAS_SKILL' THEN 2 ELSE 3 END,
         sourceId, targetId
LIMIT $rowLimit
RETURN {id: sourceId, type: sourceType, label: coalesce(source.name, sourceKey),
        properties: properties(source)} AS source,
       {id: targetId, type: targetType, label: coalesce(target.name, targetKey),
        properties: properties(target)} AS target,
       relationshipType
