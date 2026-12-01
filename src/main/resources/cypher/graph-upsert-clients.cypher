// 프로젝트별 고객사를 표준 목록에 맞춘다. 목록에서 빠진 옛 고객사 관계는 지운다.
UNWIND $rows AS row
MATCH (project:Project {projectId: row.projectId})
OPTIONAL MATCH (project)-[old:FOR_CLIENT]->(oldClient:Client)
WHERE NOT oldClient.clientId IN [client IN row.clients | client.clientId]
WITH project, row, collect(old) AS oldRelationships
FOREACH (relationship IN oldRelationships | DELETE relationship)
FOREACH (item IN row.clients |
    MERGE (client:Client {clientId: item.clientId})
    SET client.name = item.name,
        client.groupName = item.groupName
    MERGE (project)-[:FOR_CLIENT]->(client)
)
