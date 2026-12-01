// 재적재 때 빠진 항목이 남지 않도록 이 직원의 관계만 지운다. 노드는 다른 직원도 쓰므로 남긴다.
MATCH (:Employee {employeeId: $employeeId})-[relationship:PARTICIPATED_IN|HAS_SKILL]->()
DELETE relationship
