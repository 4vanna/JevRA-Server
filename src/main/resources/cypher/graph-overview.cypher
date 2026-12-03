// 인재 분석 첫 화면의 점 구름. 노드 수 제한 없이 노드마다 최소 정보만 돌려준다.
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
WHERE (size($nodeTypes) = 0 OR nodeType IN $nodeTypes)
  // 조회 범위 밖 직원은 빼고, 이웃 수에도 넣지 않는다. $employeeIds가 null이면 전체 직원이다.
  AND (nodeType <> 'EMPLOYEE' OR $employeeIds IS NULL OR nodeKey IN $employeeIds)
// degree는 노드 상세의 neighborCounts처럼 서로 다른 이웃 노드 수다. 같은 프로젝트의 여러 참여 행은 한 번만 센다.
OPTIONAL MATCH (node)--(neighbor)
WHERE $employeeIds IS NULL
   OR NOT (neighbor:Employee OR neighbor:DemoEmployee OR neighbor:SampleEmployee)
   OR toString(coalesce(neighbor.employeeId, neighbor.id)) IN $employeeIds
WITH node, nodeType, nodeKey, count(DISTINCT neighbor) AS degree
WHERE $includeIsolated OR degree > 0
RETURN nodeType + ':' + nodeKey AS id,
       nodeType AS type,
       coalesce(node.name, node.title, nodeKey) AS label,
       degree
ORDER BY degree DESC, id
