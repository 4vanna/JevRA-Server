# JevRa-be

JevRA 서비스의 Spring Boot 백엔드 서버입니다.

## 개발 환경

- Java 17
- Gradle Wrapper 사용
- **Docker** (테스트 실행 시 Testcontainers PostgreSQL `pgvector/pgvector:pg18` 컨테이너를 자동 기동하므로 Docker 실행 필요)

## 패키지 구조

도메인별(package-by-feature) 구조를 기준으로 작성합니다.

```text
com.jevra.server
├── JevraServerApplication.java   # 루트에는 진입점만 배치
├── common/                       # 공통 예외 처리·헬스체크 등
├── config/                       # 보안·CORS·DB·트랜잭션 설정
├── auth/                         # 인증·토큰·이메일 인증 (DTO는 auth/dto/)
├── user/                         # 계정·역할·내 정보 (DTO는 user/dto/)
├── ai/                           # AI 서버 연동 클라이언트·요청/응답 DTO
├── chat/                         # 챗봇 질의 중계 (DTO는 chat/dto/)
├── profile/                      # 경력 파일 업로드·처리 상태
├── review/                       # HR 검토·승인
├── entity/                       # 표준 엔티티·구성원·프로젝트
└── graph/                        # 지식그래프 탐색·검색
```

- **최상위:** `common/`, `config/`와 도메인 패키지(`auth/`, `user/`, `profile/`, `ai/`, `graph/` 등)로 나눕니다. 루트 패키지에는 `JevraServerApplication`만 둡니다.
- **도메인 내부:** 요청·응답 DTO는 `<domain>/dto/`로 분리하고, Controller·Service·Repository·모델은 도메인 루트에 둡니다.
- **리소스(`src/main/resources`):** 용도별로 분리합니다(`db/migration/`, `cypher/` 등).

## 빌드 및 테스트

```bash
./gradlew clean build
```

- 통합 테스트는 Testcontainers로 PostgreSQL(`pgvector/pgvector:pg18`) 컨테이너를 띄워 Flyway 마이그레이션과 함께 검증합니다.
- 로컬에서 `./gradlew test` / `./gradlew build`를 실행하기 전에 **Docker(Docker Desktop 등)가 실행 중**이어야 합니다.

## 로컬 DB 실행 (`JevRA-Infra`)

로컬에서 서버를 띄울 때는 [`JevRA-Infra`](https://github.com/4vanna/JevRA-Infra) 저장소의 `compose.yaml`로 PostgreSQL(`pgvector`)과 Neo4j를 실행합니다.

```bash
# JevRA-Infra 저장소 루트에서 .env 설정 후 실행
docker compose up -d
```

- PostgreSQL: `localhost:5432`
- Neo4j: `localhost:7474` (Browser), `bolt://localhost:7687`

## 로컬 실행

```bash
SPRING_DATASOURCE_URL=jdbc:postgresql://localhost:5432/jevra \
PGUSER=jevra \
PGPASSWORD=your-password \
NEO4J_PASSWORD=your-neo4j-password \
JWT_SECRET=local-dev-secret-key-at-least-32-bytes \
./gradlew bootRun
```

- 기본 포트: 8080
- 서버 기동 시 Flyway가 `src/main/resources/db/migration/`의 마이그레이션을 자동 적용합니다.

### 직원 명단 적재

가상 프로필 200명(V001~V200)을 PostgreSQL `employee`에 넣습니다. 경력 MD 업로드, HR 사용자 관리, 팀장 조회 범위가 이 명단을 씁니다.
AI 전처리 결과(`JevRA-AI/out/preprocessed`)의 구성원 ID만 넣고, 이미 있는 직원은 건드리지 않습니다. 직무·스킬셋 등 경력 데이터는 넣지 않습니다.
`JevRA-AI/out/`은 `.gitignore` 대상이므로 새로 clone한 환경이면 먼저 `JevRA-AI`에서 `python src/preprocess/run.py data/generated/*.md --out out`을 실행해 전처리 결과를 생성하세요.
`employee` 테이블은 Flyway가 만들므로 서버를 한 번 띄운 DB에서 실행합니다.

```bash
SPRING_DATASOURCE_URL=jdbc:postgresql://localhost:5432/jevra \
PGUSER=jevra \
PGPASSWORD=your-password \
./gradlew loadEmployees                      # AI 저장소가 ../JevRA-AI가 아니면 --args=<경로>
```

## 상태 확인

```bash
curl http://localhost:8080/health
```

정상 응답:

```json
{"status":"ok"}
```

현재 상태 확인 API는 서버의 HTTP 응답 여부를 확인합니다.
DB와 외부 서비스 연결 상태는 검사하지 않습니다.

## 환경변수

사용 가능한 변수의 예시는 `.env.example`을 참고합니다.

| 변수 | 기본값 | 용도 |
|---|---|---|
| SERVER_PORT | 8080 | 서버 실행 포트 |
| SPRING_DATASOURCE_URL | 없음 (필수) | PostgreSQL JDBC URL (예: `jdbc:postgresql://localhost:5432/jevra`) |
| PGUSER | 없음 (필수) | PostgreSQL 사용자명 |
| PGPASSWORD | 없음 (필수) | PostgreSQL 비밀번호 |
| NEO4J_URI | bolt://localhost:7687 | Neo4j Bolt URI |
| NEO4J_USERNAME | neo4j | Neo4j 사용자명 |
| NEO4J_PASSWORD | 없음 (필수) | Neo4j 비밀번호 |
| AI_SERVER_URL | http://localhost:8000 | AI 서버 주소 |
| JWT_SECRET | 없음 (필수) | Access 토큰 서명 키. 32바이트 이상 |
| CORS_ALLOWED_ORIGINS | app://jevra,http://localhost:5173 | API 호출을 허용할 출처 (쉼표 구분) |

포트 변경 예시:

```bash
SERVER_PORT=8082 ./gradlew bootRun
```

현재 실행 구성은 `.env` 파일을 자동으로 읽지 않습니다.
로컬 실행 시에는 위와 같이 환경변수를 명령 앞에 지정합니다.


## Docker 실행

Docker가 실행 중인 환경에서 저장소 루트에서 진행합니다.

### 이미지 빌드

```bash
docker build -t jevra-be:local .
```

### 컨테이너 실행

```bash
docker run -d --name jevra-be-check -p 8083:8080 jevra-be:local
```

- 로컬 접속 포트: 8083
- 컨테이너 내부 포트: 8080
- 기본 서버 실행에 필요한 별도 환경변수: 없음

### 상태 확인

```bash
curl http://localhost:8083/health
```

정상 응답:

```json
{"status":"ok"}
```

### 테스트 컨테이너 종료 및 삭제

```bash
docker stop jevra-be-check
docker rm jevra-be-check
```

### 검증 결과

- Docker 이미지 빌드 성공
- 컨테이너 실행 후 `/health` 정상 응답 확인

현재 검증 범위는 기본 서버 기동과 HTTP 응답이며,
DB 및 AI 서버 연동은 후속 작업에서 진행합니다.

## 그래프 조회 API

모두 `Authorization: Bearer {accessToken}`이 필요합니다. 노드 ID는 `종류:ID` 형식입니다. (예: `EMPLOYEE:V069`)

| 메서드 | 경로 | 파라미터 | 설명 |
|---|---|---|---|
| GET | /api/v1/graph | `centerNodeId`, `depth`(1~2, 기본 1), `limitNodes`(1~10, 기본 10), `limitEdges`(1~200, 기본 100), `nodeTypes` | 그래프 조회. 한도 때문에 일부만 반환하면 `truncated`가 `true` |
| GET | /api/v1/graph/overview | `nodeTypes`, `includeIsolated`(기본 `false`) | 인재 분석 첫 화면의 점 구름. 노드 수 제한 없이 노드마다 `id`, `type`, `label`, `degree`(서로 다른 이웃 수)를 연결 많은 순으로, 종류별 개수를 `countsByType`으로 반환. 기본값에서는 관계가 없는 노드를 뺌 |
| GET | /api/v1/graph/nodes/{nodeId} | - | 노드 상세와 종류별 이웃 수(`neighborCounts`) |
| GET | /api/v1/graph/nodes/{nodeId}/neighbors | `types`, `limit`(1~10, 기본 10), `cursor` | 이웃 확장. `nextCursor`를 `cursor`로 보내 이어서 조회하고, `null`이면 끝 |

- `nodeTypes`: `EMPLOYEE`, `PROJECT`, `SKILL`, `CLIENT`
- `types`: `PARTICIPATED_IN`, `HAS_SKILL`, `FOR_CLIENT`, `WORKED_WITH`
- 잘못된 파라미터는 400, 상세·이웃 확장에서 없는 노드는 404, Neo4j에 연결할 수 없으면 503을 응답합니다.
- [역할별 조회 범위](#역할별-조회-범위) 밖 직원은 노드·관계·이웃 수·`degree`에서 빠집니다. 범위 밖 직원 노드를 상세·이웃 확장·`centerNodeId`로 직접 열면 403(`AUTH_FORBIDDEN`)입니다.

## 그래프 검색 (챗봇 내부)

별도 HTTP 주소는 없습니다. [챗봇 API](#챗봇-api)(`POST /api/v1/chat`)에서 AI가 질문을 해석해 `query`(JevRA-AI `docs/chatbot_query.md`)를 돌려주면, 서버가 `GraphSearchService`로 로그인 사용자의 조회 범위 안에서 검색합니다. 아래는 목적(`intent`)별 조회 내용입니다.

| intent | 조회 |
|---|---|
| `employee_search` | 조건에 맞는 직원 |
| `similar_experience` | `target.similarToProjectId`가 있으면 그 프로젝트와 기술이 겹치는 직원(다른 조건도 함께 적용), 없으면 조건에 맞는 직원 |
| `project_review` | 조건에 맞는 프로젝트와 전체 기술·참여자 |
| `employee_detail` | `target.employeeId`의 보유기술·프로젝트 전체 |
| `short_term_support` | 로그인한 팀장이 지금 맡은 팀의 현재 팀원(본인 제외) 중 조건에 맞고 투입 가능한 직원. 시점이 없으면 이번 달 기준. 팀장이 아니거나 현재 팀원이 없으면 `status: NO_TEAM`, 안내 `message`, 빈 결과 |
| `available_staff` | [역할별 조회 범위](#역할별-조회-범위) 안에서 조건에 맞고 투입 시점(`filters.availability`)에 투입 가능한 직원. 시점이 없으면 이번 달 기준. 투입 일정 데이터가 없어 참여 기록으로 추정 |
| `growth_check` | `target.employeeName` 직원 한 명을 전사에서 같은 기술을 가진 직원과 비교할 자료(`compare`). 결과는 그 직원, `graph`는 비어 있음. 같은 이름이 여럿이면 그 직원들을 돌려줘 챗봇이 되묻고, 없거나 조회 범위 밖이면 빈 결과 |
| `skill_distribution` | 지원 예정 (`status: PLANNED`, 빈 결과) |

- 검색 결과: `{status, message, results, graph, compare}` (챗봇 답변에 그대로 담깁니다). `compare`는 `growth_check`에만 있고 나머지는 `null`입니다. `graph`는 찾은 노드(최대 10개)와 그 노드끼리의 관계만 담습니다. 펼치기는 이웃 확장 API를 사용합니다.
- 직원 결과에는 후보 랭킹 근거(`jobIds`, `skillsetIds`, `memberSkillIds`, `projects[]` 등)가 함께 있습니다. 그래프에 없는 `availableFrom`은 `null`입니다.
- `skillIds`와 `memberSkillIds`가 함께 오면 같은 기술로 보고 둘 중 하나만 있어도 충족입니다.
- `availability`와 `projectStatus`는 참여 기록의 진행 여부와 종료일로 추정합니다.
- 직무·직무등급·스킬셋은 직원 노드의 속성(`jobIds`, `jobGradeIds`, `skillsetIds`)으로 적재되어 검색 조건으로 쓸 수 있습니다. 노드가 아니라서 그래프 화면에는 보이지 않습니다.
- 자격·팀은 그래프에 적재되지 않아, 이 조건이 있으면 결과가 나오지 않습니다.
- `growth_check`의 `compare`: `{status, basis, skillset{id, jobId}, target{id, name, years, level, grade}, holders[]}`.
  - `memberSkillIds`를 물었으면 `basis: MEMBER_SKILL`로 그 보유기술 숙련도(1~3)와 총 경력을, 아니면 `basis: SKILLSET`으로 스킬셋 숙련도(1~5)와 그 직무 경력을 비교합니다. 스킬셋은 물은 것 중 대상이 가진 것, 없으면 대상의 직무 경력이 가장 긴 것입니다. 대상이 그 보유기술이 없으면 `target.level`은 0입니다.
  - `holders`는 대상을 뺀 전사 보유자입니다. 조회 범위 안 직원은 `id, name, years(소수 1자리), level, grade`를, 범위 밖 직원은 `years(1년 단위), level`만 담고 순서는 매번 섞습니다.
  - 보유자가 5명 미만이거나 대상의 숙련도 정보가 없으면 `status: NOT_ENOUGH`, 안내 `message`, 빈 `holders`입니다. 판정(높아요·낮아요)은 앱이 합니다.
- 모든 목적에서 [역할별 조회 범위](#역할별-조회-범위) 밖 직원은 결과·그래프·랭킹 근거에 나오지 않습니다. `project_review`는 프로젝트는 그대로 보여주고 참여자에서만 빼며, 범위 밖 직원의 `employee_detail`은 빈 결과입니다. 챗봇 API도 같은 검색을 거칩니다.

## 챗봇 API

`POST /api/v1/chat` (Bearer). 앱은 질문만 보내고, 서버가 AI에 해석을 맡긴 뒤 그 조건으로 조회·랭킹까지 해서 돌려줍니다.

요청: `{conversationId, question, history?, pending?, option?}`. 대화는 서버에 저장하지 않으므로 앱이 보관해 함께 보냅니다.

| 응답 `type` | 내용 | 앱이 할 일 |
|---|---|---|
| `answer` | `status`(`OK`, `PLANNED`, `NO_TEAM`), `message`, `query`, `resolved`, `results`, `graph` | `query`를 다음 질문의 `history` assistant 턴에 담아 보냄 |
| `clarify` | `about`, `question`, `options`, `resolved`, `pending` | 고른 보기를 `option`, 그 `label`을 `question`, 받은 `pending`을 그대로 보냄 |
| `notice` | `reason`, `message` | 안내 표시 |

- 사람 목록(2명 이상)은 AI 후보 랭킹 순서이고 `fitScore`, `fitLabel`, `reasons`, `unmet`이 함께 있습니다. 랭킹에 실패하면 조회 순서 그대로이고 값은 `null` 또는 빈 목록입니다.
- 같은 이름의 직원이 여러 명이면 `clarify`(`about: target`)로 되묻습니다.
- 오류는 ProblemDetail에 `code`를 담습니다: 400 `CLIENT_VALIDATION_ERROR`, 404 `CLIENT_RESOURCE_NOT_FOUND`, 503 `AI_UNAVAILABLE`, 503 `GRAPH_UNAVAILABLE`
- AI 해석과 랭킹은 각각 최대 40초(`ai.chat.read-timeout`)까지 기다립니다.

## 인증 API

허용 도메인(`ALLOWED_EMAIL_DOMAINS`, 기본값 `sk.com`) 이메일 회원가입과 이메일·비밀번호 로그인을 지원합니다.
로그인에 성공하면 Access 토큰(JWT, 30분)과 Refresh 토큰(14일)을 발급합니다.

| 메서드 | 경로 | 인증 | 설명 |
|---|---|---|---|
| POST | /api/v1/auth/signup | 없음 | 회원가입 `{email, password, name, role, employeeId?}` (role: PM, HR, TEAM_LEAD, EMPLOYEE) |
| POST | /api/v1/auth/login | 없음 | 로그인 `{email, password}` |
| POST | /api/v1/auth/refresh | 없음 | 토큰 재발급 `{refreshToken}` |
| POST | /api/v1/auth/logout | 없음 | 로그아웃 `{refreshToken}` |
| GET | /api/v1/users/me | Bearer | 내 정보 (HR이 지정한 현재 팀 `team` 포함) |

로그인·재발급 응답:

```json
{
  "accessToken": "eyJ...",
  "tokenType": "Bearer",
  "expiresIn": 1800,
  "refreshToken": "랜덤 문자열",
  "user": {"id": 1, "email": "pm@sk.com", "name": "홍길동", "role": "PM", "employeeId": "V072",
           "team": {"id": "T001", "name": "Intelli. Control System ADU"}}
}
```

- 보호된 API는 `Authorization: Bearer {accessToken}` 헤더로 호출합니다.
- Access 토큰이 만료되면(401) `/api/v1/auth/refresh`로 새 토큰을 받습니다. Refresh 토큰은 한 번만 쓸 수 있으며, 응답의 새 Refresh 토큰으로 교체합니다.
- 이미 쓴 Refresh 토큰이 다시 들어오면 탈취로 보고 그 사용자의 Refresh 토큰을 모두 폐기합니다.
- Access 토큰의 `role` 클레임은 `ROLE_PM`, `ROLE_HR`, `ROLE_TEAM_LEAD`, `ROLE_EMPLOYEE` 권한으로 바뀝니다.
- `employeeId`가 연결된 계정은 Access 토큰에 `employeeId` 클레임이 함께 포함됩니다.
- `user.team`은 HR이 지정한 현재 팀입니다. 구성원 ID가 없거나 팀이 없으면 `null`입니다.
- HR이 삭제한 계정은 로그인·재발급이 401이고, 남은 Access 토큰으로 `/users/me`를 불러도 401입니다.

### HR 사용자 관리 API

모두 HR 전용입니다 (다른 역할은 403).

| 메서드 | 경로 | 설명 |
|---|---|---|
| GET | /api/v1/admin/users | 활성 사용자 목록. `q`(이름·이메일·구성원 ID), `role`, `teamId`, `page`(기본 0), `size`(1~100, 기본 20) |
| PATCH | /api/v1/admin/users/{userId} | `{role?, teamId?, jobId?, position?}` 부분 수정. 보내지 않은 칸은 그대로, 빈 문자열은 지정 해제 |
| DELETE | /api/v1/admin/users/{userId} | 소프트 삭제 + Refresh 토큰 전체 폐기. 이미 삭제됐으면 그대로 204 |

목록 항목: `{userId, email, name, role, employeeId, team: {id, name}, job: {id, name}, position, createdAt}` (수정 응답도 같은 모양)

- 팀을 바꾸면 소속 이력(`organization_membership`)의 현재 행을 오늘 날짜로 끝내고 새 행을 추가합니다. 직원 명단에 없던 구성원은 계정 이름으로 만듭니다.
- `role: "TEAM_LEAD"`와 `teamId`를 함께 보내면 그 팀의 팀장이 됩니다 (기존 팀장의 팀장 지정은 해제되며, 기존 팀장의 역할(`TEAM_LEAD`)은 자동 강등되지 않으므로 필요 시 별도로 변경합니다). 팀장이 아니게 되거나 팀장 계정이 삭제되면 맡던 팀의 팀장 지정도 함께 해제됩니다.
- 대표 직무(`jobId`)는 HR이 정하는 값으로, 경력기술서에서 정규화된 직무와 별개입니다.
- 역할 변경은 그 사용자의 다음 토큰 재발급 때 Access 토큰에 반영됩니다. 단, HR 사용자 관리 API는 요청자가 현재도 활성 HR인지 DB에서 확인하므로 강등·삭제된 HR은 토큰 만료 전에도 즉시 403(`HR_REQUIRED`)으로 차단됩니다.
- 오류 `code`: 400 `USER_EMPLOYEE_NOT_LINKED`(구성원 ID 없는 계정에 팀·직무·직책), `TEAM_NOT_FOUND`, `JOB_NOT_FOUND`, `CANNOT_CHANGE_OWN_ROLE`, `CANNOT_DELETE_SELF` / 403 `HR_REQUIRED` / 404 `USER_NOT_FOUND`

### 역할별 API 제한

API 메서드에 `@PreAuthorize`를 붙여 역할별로 막습니다.

```java
@PreAuthorize("hasRole('HR')")                      // HR만
@PreAuthorize("hasAnyRole('PM', 'TEAM_LEAD')")      // PM, 팀장
```

허용되지 않은 역할로 호출하면 403, 토큰이 없거나 잘못되면 401을 응답합니다.

### 역할별 조회 범위

직원 데이터를 보여주는 프로필·그래프·검색·챗봇 API는 `ProfileAccessScope`로 같은 범위를 적용합니다 (팀 결정 11·12).

| 역할 | 볼 수 있는 직원 |
|---|---|
| `HR`, `PM` | 전사 |
| `TEAM_LEAD` | `team.leader_employee_id`가 본인인 팀의 현재 유효 소속(`organization_membership`의 `is_current`, `is_active`) 팀원 + 본인 |
| `EMPLOYEE` | 본인 |
| 역할이 없거나 모르는 역할, 직원이 연결되지 않은 팀장·직원 | 없음 |

- 범위 밖 직원은 목록·그래프·근거에서 빠지고, 그 직원을 직접 열면 403입니다.
- `employee.current_team_id`는 표시용 캐시라 범위 계산에 쓰지 않습니다.
- 역할 4종 × 주요 API 권한은 `AccessScopeMatrixTests`에서 확인합니다.

### 역할 추가 방법

1. `user/Role.java`에 역할 값을 추가합니다. DB(`users.role`은 문자열)와 토큰 발급 코드는 수정하지 않습니다.
2. 새 역할이 써야 하는 API의 `@PreAuthorize`에 역할을 추가합니다.
3. Client의 가입 화면 역할 선택지와 역할별 화면 분기에 반영합니다.

현재는 한 사용자당 역할이 1개입니다. 한 사용자가 여러 역할을 가져야 하면 `user_roles` 테이블과 `roles` 클레임으로 구조를 바꿔야 합니다.

현재는 회원가입 시 역할을 직접 선택합니다(데모용). 권한이 큰 역할(HR, 팀장 등)은 이후 가입 시 선택을 막고 HR 또는 관리자가 부여하도록 바꿀 예정입니다.

### DB 마이그레이션 (Flyway)

서버 시작 시 Flyway가 `src/main/resources/db/migration/`의 마이그레이션(`V1__auth_tables.sql`, `V2__add_users_google_id.sql` 등)을 순서대로 적용합니다.
기존 RDS 테이블이 이미 있는 환경에서는 `baseline-on-migrate=true`, `baseline-version=1` 설정으로 `V1`을 baseline으로 기록한 뒤 `V2`부터 적용합니다.

- 기존 RDS에 Flyway를 최초 적용하기 전 `pg_dump` 백업을 수행하고, `V1` 기준 테이블(`users`, `refresh_tokens`, `email_verifications`)이 모두 존재하는지 확인합니다.

