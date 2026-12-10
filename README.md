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
├── JevraServerApplication.java   # 루트 진입점
├── common/                       # 공통 예외 처리·헬스체크·정규화 키(LookupKeys) 등
├── config/                       # 보안·CORS·OpenAPI(Swagger)·DB·트랜잭션 설정
├── auth/                         # 인증·토큰 발급/재발급/로그아웃 (DTO는 auth/dto/)
├── user/                         # 계정·역할·내 정보·HR 사용자 관리(admin/)
├── ai/                           # AI 서버 연동 클라이언트·요청/응답 DTO
├── chat/                         # 챗봇 질의 중계·에이전트 응답 pass-through
├── employee/                     # 직원 목록·통합 프로필·검색·보유자·투입 가능성
├── profile/                      # 경력 파일 업로드·제출·팀장 검토·원문 근거·접근 범위
├── review/                       # HR 묶음/개별 검토·판정 이력·확정 투영·그래프 동기화
├── standard/                     # 11종 표준 마스터·별칭·프로젝트 공식 관계·내부 내보내기
├── graph/                        # Neo4j 그래프 적재·동기화·검증
└── controller/ service/ repository/ dto/  # Neo4j 그래프 조회·검색 계층
```

- **최상위:** `common/`, `config/`와 도메인 패키지(`auth/`, `user/`, `employee/`, `profile/`, `review/`, `standard/`, `chat/`, `ai/`, `graph/`)로 구성되며, 그래프 탐색·검색 계층은 `controller/`, `service/`, `repository/`, `dto/`에 위치합니다.
- **도메인 내부:** 요청·응답 DTO는 `<domain>/dto/`로 분리하고, Controller·Service·Repository·모델은 도메인 루트에 둡니다.
- **리소스(`src/main/resources`):** `db/migration/`(Flyway SQL), `cypher/`(Neo4j 쿼리), `seed/`(`standard.yml`) 등으로 분리합니다.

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

전체 설정 키와 기본값은 `src/main/resources/application.properties`를 기준으로 합니다.

| 변수 | 기본값 | 용도 |
|---|---|---|
| `SERVER_PORT` | `8080` | 서버 실행 포트 |
| `SPRING_DATASOURCE_URL` | 없음 (필수) | PostgreSQL JDBC URL (예: `jdbc:postgresql://localhost:5432/jevra`) |
| `PGUSER` | 없음 (필수) | PostgreSQL 사용자명 |
| `PGPASSWORD` | 없음 (필수) | PostgreSQL 비밀번호 |
| `NEO4J_URI` | `bolt://localhost:7687` | Neo4j Bolt URI |
| `NEO4J_USERNAME` | `neo4j` | Neo4j 사용자명 |
| `NEO4J_PASSWORD` | 없음 (필수) | Neo4j 비밀번호 |
| `AI_SERVER_URL` | `http://localhost:8000` | AI 서버 주소 |
| `JWT_SECRET` | 없음 (필수) | Access 토큰 서명 키 (32바이트 이상) |
| `ALLOWED_EMAIL_DOMAINS` | `sk.com` | 회원가입 허용 이메일 도메인 (쉼표 구분) |
| `SLACK_AUTH_ENABLED` | `false` | Slack OIDC 로그인 활성화 여부 (`POST /api/v1/auth/slack`) |
| `SLACK_CLIENT_ID` / `SLACK_CLIENT_SECRET` | 빈 값 | Slack App OIDC 자격증명 (K8s `slack-secret`) |
| `SLACK_ALLOWED_TEAM_ID` | 빈 값 | 허용 Slack 워크스페이스 ID (`T...`, 비우면 모든 워크스페이스 허용) |
| `SLACK_ALLOWED_REDIRECT_URIS` | `http://localhost:5173/auth/slack/callback` | 허용 OAuth 콜백 URI (쉼표 구분) |
| `SLACK_NOTIFY_MODE` | `mock` | Slack Bot 알림 모드 (`real` / `mock`) |
| `SLACK_BOT_TOKEN` | 빈 값 | Slack Bot User OAuth Token (`xoxb-...`, K8s `slack-secret`) |
| `SLACK_HR_REVIEW_CHANNEL_ID` | 빈 값 | HR 검토 대기 알림 채널 ID (`C...`, 봇 `/invite` 필요) |
| `FRONTEND_BASE_URL` | `http://localhost:8080` | Slack 알림 버튼이 여는 **서버** 주소. 버튼은 `{URL}/open/hr/review`, `/open/manager/review`, `/open/career/upload` 중계 페이지를 열고, 이 페이지가 `jevra://open/...`로 앱을 띄웁니다 |
| `SLACK_PROJECT_END_CRON` | `0 0 9 * * *` | 프로젝트 종료 DM 배치 cron 표현식 (`Asia/Seoul`) |
| `SLACK_LOOKUP_BY_EMAIL_ENABLED` | `true` | Slack 미연동 사용자, 또는 봇과 다른 워크스페이스(`auth.test` `team_id` 기준)로 연동된 사용자 DM 시 `users.lookupByEmail` fallback 여부 (미연동 사용자만 결과 캐시) |
| `CORS_ALLOWED_ORIGINS` | `app://jevra,http://localhost:5173` | API 호출 허용 출처 (쉼표 구분) |
| `STORAGE_TYPE` | `local` | 경력 MD 원본 저장소 (`local` 또는 `s3`) |
| `STORAGE_LOCAL_ROOT` | `data/profile-files` | `STORAGE_TYPE=local`일 때 로컬 저장 루트 |
| `S3_BUCKET` / `S3_REGION` | 빈 값 | `STORAGE_TYPE=s3`일 때 S3 버킷명·리전 (배포 환경은 IRSA 사용) |
| `STANDARD_SEED_ENABLED` | `true` | 기동 시 `standard.yml` 표준 마스터 seed 적재 여부 |
| `STANDARD_SEED_LOCATION` | `classpath:seed/standard.yml` | 표준 마스터 seed 경로 |
| `BE_STANDARDS_TOKEN` | 빈 값 | 내부 표준 내보내기(`GET /internal/api/v1/standards/export`) 정적 Bearer 토큰 |
| `AI_STANDARDS_REFRESH_MODE` | `real` | 표준/별칭 변경 시 AI 갱신 통지 모드 (`real` / `mock`) |
| `AI_NORMALIZE_MODE` | `real` | 경력 정규화 AI 호출 모드 (`real` / `mock`, `AI_NORMALIZE_MOCK_SCENARIO=auto`) |
| `AI_HR_DECISIONS_MODE` | `AI_NORMALIZE_MODE` | HR 확정 결과 AI 통지 모드 (`real` / `mock`) |
| `REVIEW_GRAPH_SYNC_ENABLED` | `true` | HR 확정 후 Neo4j 자동 그래프 동기화 훅 활성화 여부 |
| `SWAGGER_ENABLED` | `false` | Swagger UI(`/swagger-ui.html`) · OpenAPI JSON(`/v3/api-docs`) 활성화 |
| `SWAGGER_AUTH_ENABLED` | `false` | `true`면 Swagger 경로에 기존 JevRA DB 계정 기반 HTTP Basic Auth 강제 |
| `SWAGGER_ALLOWED_EMAILS` | 빈 값 | Swagger 접근 허용 이메일 (쉼표 구분, 비우면 활성 계정 전체 허용) |

포트 변경 예시:

```bash
SERVER_PORT=8082 ./gradlew bootRun
```

현재 실행 구성은 `.env` 파일을 자동으로 읽지 않습니다. 로컬 실행 시 환경변수를 명령 앞에 지정합니다.

## API 문서 (Swagger UI)

외부 노출을 막기 위해 기본값은 비활성화(`SWAGGER_ENABLED=false`)입니다. 로컬에서 열 때는 `SWAGGER_ENABLED=true`로 실행합니다.

- Swagger UI: `http://localhost:8080/swagger-ui.html`
- OpenAPI JSON: `http://localhost:8080/v3/api-docs` (`/api/v1/**` 대상)
- 배포 환경에서 노출할 때는 `SWAGGER_AUTH_ENABLED=true`로 HTTP Basic Auth(DB 활성 계정, `SWAGGER_ALLOWED_EMAILS`로 제한 가능)를 적용합니다.

## Docker 실행

Docker가 실행 중인 환경에서 저장소 루트에서 진행합니다.

### 이미지 빌드

```bash
docker build -t jevra-be:local .
```

### 컨테이너 실행

```bash
docker run -d --name jevra-be-check -p 8083:8080 \
  -e SPRING_DATASOURCE_URL=jdbc:postgresql://host.docker.internal:5432/jevra \
  -e PGUSER=jevra \
  -e PGPASSWORD=your-password \
  -e NEO4J_URI=bolt://host.docker.internal:7687 \
  -e NEO4J_PASSWORD=your-neo4j-password \
  -e JWT_SECRET=local-dev-secret-key-at-least-32-bytes \
  jevra-be:local
```

- 로컬 접속 포트: `8083` (컨테이너 내부 `8080`)
- 필수 환경변수: `SPRING_DATASOURCE_URL`, `PGUSER`, `PGPASSWORD`, `NEO4J_PASSWORD`, `JWT_SECRET`

### 상태 확인 및 종료

```bash
curl http://localhost:8083/health   # {"status":"ok"}
docker stop jevra-be-check && docker rm jevra-be-check
```

## 그래프 조회 API

모두 `Authorization: Bearer {accessToken}`이 필요합니다. 노드 ID는 `종류:ID` 형식입니다. (예: `EMPLOYEE:V069`)

| 메서드 | 경로 | 파라미터 | 설명 |
|---|---|---|---|
| GET | `/api/v1/graph` | `centerNodeId`, `depth`(1~2, 기본 1), `limitNodes`(1~10, 기본 10), `limitEdges`(1~200, 기본 100), `nodeTypes` | 그래프 조회. 한도 때문에 일부만 반환하면 `truncated`가 `true` |
| GET | `/api/v1/graph/overview` | `nodeTypes`, `includeIsolated`(기본 `false`) | 인재 분석 첫 화면의 점 구름. 노드 수 제한 없이 `id`, `type`, `label`, `degree`와 종류별 개수(`countsByType`)를 반환. `EMPLOYEE` 노드는 산점도 지표 `m(level, years, skill, career)`, 스킬셋(`ssIds`, `ssLevels`, `ssYears`), 보유기술(`pfIds`, `pfLevels`), 참여 요약(`parts`)을 포함 |
| GET | `/api/v1/graph/nodes/{nodeId}` | - | 노드 상세와 종류별 이웃 수(`neighborCounts`) |
| GET | `/api/v1/graph/nodes/{nodeId}/neighbors` | `types`, `limit`(1~10, 기본 10), `cursor` | 이웃 확장. `nextCursor`를 `cursor`로 보내 이어서 조회하고, `null`이면 끝 |

- `nodeTypes`: `EMPLOYEE`, `PROJECT`, `SKILL`, `CLIENT`
- `types`: `PARTICIPATED_IN`, `HAS_SKILL`, `FOR_CLIENT`, `WORKED_WITH`
- 잘못된 파라미터는 400, 상세·이웃 확장에서 없는 노드는 404, Neo4j에 연결할 수 없으면 503을 응답합니다.
- [역할별 조회 범위](#역할별-조회-범위) 밖 직원은 노드·관계·이웃 수·`degree`에서 빠집니다. 범위 밖 직원 노드를 상세·이웃 확장·`centerNodeId`로 직접 열면 403(`AUTH_FORBIDDEN`)입니다.

## 그래프 검색 (챗봇 내부)

별도 HTTP 주소는 없습니다. [챗봇 API](#챗봇-api)(`POST /api/v1/chat`)에서 AI가 `query`를 돌려줄 때, 서버가 `GraphSearchService`로 로그인 사용자의 조회 범위 안에서 검색합니다. 아래는 목적(`intent`)별 조회 내용입니다.

| intent | 조회 |
|---|---|
| `employee_search` | 조건에 맞는 직원 |
| `similar_experience` | `target.similarToProjectId`가 있으면 그 프로젝트와 기술이 겹치는 직원(다른 조건도 함께 적용), 없으면 조건에 맞는 직원 |
| `project_review` | 조건에 맞는 프로젝트와 전체 기술·참여자 |
| `employee_detail` | `target.employeeId`의 보유기술·프로젝트·고객사·도메인 전체 |
| `short_term_support` | 로그인한 팀장이 지금 맡은 팀의 현재 팀원(본인 제외) 중 조건에 맞고 투입 가능한 직원. 시점이 없으면 이번 달 기준. 팀장이 아니거나 현재 팀원이 없으면 `status: NO_TEAM`, 안내 `message`, 빈 결과 |
| `available_staff` | [역할별 조회 범위](#역할별-조회-범위) 안에서 조건에 맞고 투입 시점(`filters.availability`)에 투입 가능한 직원. 시점이 없으면 이번 달 기준. 투입 일정 데이터가 없어 참여 기록으로 추정 |
| `growth_check` | `target.employeeName` 직원 한 명을 전사에서 같은 기술을 가진 직원과 비교할 자료(`compare`). 결과는 그 직원, `graph`는 비어 있음. 같은 이름이 여럿이면 그 직원들을 돌려줘 챗봇이 되묻고, 없거나 조회 범위 밖이면 빈 결과 |
| `skill_distribution` | 조건에 맞는 조회 범위 내 직원들의 기술·역할·도메인·고객사·직무·스킬셋별 막대 집계(`distribution`: `{totalEmployees, skills, roles, domains, clients, jobs, skillsets}`) |

- 검색 결과: `{status, message, results, graph, compare, distribution}` (`names` 표준 ID → 표준 이름 사전과 함께 챗봇 답변에 담깁니다). `compare`는 `growth_check`, `distribution`은 `skill_distribution`에만 채워집니다. `graph`는 찾은 노드(최대 10개)와 그 노드끼리의 관계만 담으며, 펼치기는 이웃 확장 API를 사용합니다.
- `skillIds`와 `memberSkillIds`가 함께 오면 같은 기술로 보고 둘 중 하나만 있어도 충족입니다. `personSkills`(기술 그룹), `minCareerYears`·`maxCareerYears`, `projectStatus`(`ongoing`/`ended`), `period`, `availability` 조건을 지원합니다.
- `availability`와 `projectStatus`는 참여 기록의 진행 여부와 종료일로 추정합니다.
- 직무(`jobIds`), 직무등급(`jobGradeIds`), 스킬셋(`skillsetIds`), 자격증(`certificationIds`), 현재 팀(`teamIds`)은 `EMPLOYEE` 노드 속성으로 적재되어 검색 조건으로 쓸 수 있습니다(별도 그래프 노드 아님).
- `growth_check`의 `compare`: `{status, basis, skillset{id, jobId}, target{id, name, years, level, grade}, holders[]}`.
  - `memberSkillIds`를 물었으면 `basis: MEMBER_SKILL`로 보유기술 숙련도(1~3)와 총 경력을, 아니면 `basis: SKILLSET`으로 스킬셋 숙련도(1~5)와 직무 경력을 비교합니다. 대상이 그 보유기술이 없으면 `target.level`은 0입니다.
  - `holders`는 대상을 뺀 전사 보유자입니다. 조회 범위 안 직원은 `id, name, years(소수 1자리), level, grade`를, 범위 밖 직원은 `years(1년 단위), level`만 담고 순서는 매번 섞습니다.
  - 보유자가 5명 미만(`MIN_HOLDERS = 5`)이거나 대상의 숙련도 정보가 없으면 `status: NOT_ENOUGH`, 안내 `message`, 빈 `holders`입니다.
- 모든 목적에서 [역할별 조회 범위](#역할별-조회-범위) 밖 직원은 결과·그래프·랭킹 근거에 나오지 않습니다.

## 챗봇 API

`POST /api/v1/chat` (`API-042`, Bearer). 앱은 질문만 보내고, 서버가 로그인 사용자의 Bearer 토큰을 AI에 전달해 질의를 처리합니다. AI 에이전트가 최종 `type: "answer"`를 직접 돌려주면 그대로 전달(pass-through)하고, 기존 `query` 해석 응답이면 서버가 `GraphSearchService`로 조회·랭킹해 반환합니다.

요청: `{conversationId, question, history?, pending?, option?}`. 대화는 서버에 저장하지 않으므로 앱이 보관해 함께 보냅니다.

| 응답 `type` | 주요 필드 | 앱이 할 일 |
|---|---|---|
| `answer` | `status`(`OK`, `PLANNED`, `NO_TEAM`), `message`, `query`, `resolved`, `results`, `graph`, `compare`, `distribution`, `names`, `score`, `unapplied`, `evidence`, `agent` | `query`를 다음 질문의 `history` assistant 턴에 담아 보냄 |
| `clarify` | `about`, `question`, `options`, `resolved`, `pending` | 고른 보기를 `option`, 그 `label`을 `question`, 받은 `pending`을 그대로 보냄 |
| `notice` | `reason`, `message` | 안내 표시 |

- AI `answer` pass-through 시 `graph`가 비어 있거나 `null`인 일반 검색(`status == OK`, `results` 비어 있지 않음, `compare == null`, `distribution == null`)은 서버가 `GraphSearchService.graph(results)`로 그래프를 자동 보강합니다(Neo4j 장애 시 빈 그래프).
- 기존 `query` 흐름에서 사람 목록(2명 이상)은 AI 후보 랭킹 순서이며 `fitScore`, `fitLabel`, `reasons`, `unmet`을 포함합니다. 랭킹 실패 시 조회 순서 그대로 반환합니다.
- 같은 이름의 직원이 여러 명이면 `clarify`(`about: target`)로 되묻습니다.
- 오류는 ProblemDetail에 `code`를 담습니다: 400 `CLIENT_VALIDATION_ERROR`, 404 `CLIENT_RESOURCE_NOT_FOUND`, 503 `AI_UNAVAILABLE`, 503 `GRAPH_UNAVAILABLE`
- AI 해석과 랭킹은 각각 최대 40초(`ai.chat.read-timeout`)까지 기다립니다.

## 직원 조회 · 검색 · 투입 가능 여부 API

모두 Bearer 인증이 필요하며, `holders`의 범위 밖 익명 항목을 제외하면 [역할별 조회 범위](#역할별-조회-범위)가 적용됩니다.

| ID | 메서드 | 경로 | 권한 | 주요 파라미터 / 본문 | 설명 |
|---|---|---|---|---|---|
| API-034 | GET | `/api/v1/employees` | 조회 범위 | `q`, `teamId`, `page`(0), `size`(20) | 직원 목록 조회 |
| API-035 | GET | `/api/v1/employees/{employeeId}` | 조회 범위 | - | 직원 통합 프로필 상세(확정 경력·보유기술·자격·수상 + 검토 중 항목) |
| API-036 | GET | `/api/v1/availability/employees` | 조회 범위 | `startDate`, `endDate`, `startMonth`, `endMonth`, `skillIds`(합집합), `teamId`, `status`, `page`(0), `size`(20) | PM 투입 가능 인력 조회 (확정 참여 이력 기간 기반 추정) |
| 증분 | POST | `/api/v1/employees/search` | 조회 범위 | `{askedAt?, filters?, target?}` | AI 에이전트용 RDB 직원 검색(조건 일치 전원 반환). 모르는 필터 키는 `unapplied`로 안내 |
| 증분 | GET | `/api/v1/employees/holders` | 인증 전체 | `memberSkillId` 또는 `skillsetId` (택1) | 보유기술·스킬셋 보유자 목록. 범위 안은 `employeeId·name·level·경력(·jobGradeId)`, 범위 밖은 익명 `{years, level}`(1년 단위 반올림·셔플) |

- `POST /api/v1/employees/search` 지원 필터: `skillIds`, `roleIds`, `domainIds`, `clientIds`, `projectIds`, `jobIds`, `skillsetIds`, `memberSkillIds`, `certificationIds`, `teamIds`, `anyOf`, `personSkills`, `minCareerYears`, `maxCareerYears`, `careerScope`, `period`, `availability`, `projectStatus`, `sameProject`, `myTeam`, `target.employeeName`, `target.similarToProjectId`.

## 원문 근거 · 원본 행 API

| ID | 메서드 | 경로 | 권한 | 설명 |
|---|---|---|---|---|
| API-040 | GET | `/api/v1/evidence/{evidenceId}` | 조회 범위 | 그래프 관계·검색 결과 근거 ID로 출처 파일 정보와 원문 발췌 조회 |
| API-041 | GET | `/api/v1/source-rows/{sourceRowId}` | 조회 범위 | 경력 원본 파일에서 추출된 특정 행 전체 셀 조회 |

## 경력 파일 · 그래프 동기화 · 재투영 API

| ID | 메서드 | 경로 | 권한 | 주요 파라미터 | 설명 |
|---|---|---|---|---|---|
| API-017 | POST | `/api/v1/profile-files` | `HR` | `multipart/form-data` (`file`, `employeeId`) | 경력 Markdown 업로드 및 AI 정규화 시작 (단일 1MB, 요청 2MB) |
| API-019 | GET | `/api/v1/profile-files` | 조회 범위 | `employeeId`, `status`, `page`, `size` | 경력 파일 목록 조회 |
| API-020 | GET | `/api/v1/profile-files/{fileId}` | 조회 범위 | - | 경력 파일 단건 상태 조회 |
| API-022 | POST | `/api/v1/profile-files/{fileId}/processing-jobs` | `HR` | - | 경력 파일 AI 재처리 요청 |
| API-023 | GET | `/api/v1/profile-files/{fileId}/rows` | 조회 범위 | `section`, `page`(0), `size`(50) | 파일별 원문 추출 행 목록 조회 |
| API-024 | GET | `/api/v1/profile-files/{fileId}/decisions` | 조회 범위 | `status`, `entityType`, `method`, `q`, `latestOnly`(true), `page`, `size` | 파일별 정규화 판정 목록 조회 (`page`/`size` 미지정 시 전체) |
| API-025 | GET | `/api/v1/profile-files/{fileId}/graph-sync` | `HR` | - | Neo4j 그래프 반영 상태·오류 내역 조회 |
| API-026 | POST | `/api/v1/profile-files/{fileId}/graph-sync-retries` | `HR` | - | AI 재파싱 없이 실패한 Neo4j 그래프 투영만 비동기 재시도 (202 Accepted) |
| 증분 | POST | `/api/v1/profile-files/{fileId}/reproject` | `HR` | - | AI 재호출·판정 이력 변경 없이 `COMPLETED` 활성 파일의 확정 경력 테이블·Neo4j 재투영 |

## 경력 제출 · 팀장 검토 API

| ID | 메서드 | 경로 | 권한 | 주요 파라미터 | 설명 |
|---|---|---|---|---|---|
| API-053 | GET | `/api/v1/profiles/me/latest-markdown` | 인증 전체 | - | 내 최신 경력 Markdown 조회 (진행 중 제출본 → 활성 승인본 → `NONE`) |
| 증분 | GET | `/api/v1/employees/{employeeId}/profile` | 조회 범위 | - | 구성원 활성 승인 경력 Markdown 조회 (범위 밖 403, 없음 404) |
| API-054 | POST | `/api/v1/profile-submissions` | 인증 전체 | - | 본인 경력 Markdown 제출 / 보완 요청 후 재제출 |
| API-055 | GET | `/api/v1/profile-submissions/me` | 인증 전체 | `status`, `page`, `size` | 내 경력 제출 이력 목록 조회 |
| API-056 | GET | `/api/v1/profile-submissions/{submissionId}` | 본인 전용 | - | 내 경력 제출 상세 조회 (타인 403) |
| API-057 | GET | `/api/v1/team-lead/profile-submissions` | `TEAM_LEAD`, `HR` | `status`, `employeeId`, `page`, `size` | 담당 팀원(HR은 전사) 경력 제출 목록 조회 |
| API-058 | GET | `/api/v1/team-lead/profile-submissions/{submissionId}` | `TEAM_LEAD`, `HR` | - | 팀원 경력 제출 상세 및 기존 활성 승인본 비교 조회 |
| API-059 | POST | `/api/v1/team-lead/profile-submissions/{submissionId}/request-revision` | `TEAM_LEAD`, `HR` | - | 경력 보완 요청 (`REVISION_REQUESTED`) |
| API-060 | POST | `/api/v1/team-lead/profile-submissions/{submissionId}/approve` | `TEAM_LEAD`, `HR` | - | 경력 승인 및 HR 전송 (`profile_file`·`processing_job` 생성, 비동기 AI 정규화, 202 Accepted) |

## HR 정규화 검토 · 판정 이력 API

모두 **HR 전용**입니다 (다른 역할은 403).

| ID | 메서드 | 경로 | 주요 파라미터 | 설명 |
|---|---|---|---|---|
| API-027 | GET | `/api/v1/review-clusters` | `status`, `entityType`, `q`, `page`, `size` | 묶음 검토 목록 및 상태별 건수 요약 |
| API-028 | GET | `/api/v1/review-clusters/{clusterId}` | - | 묶음 검토 상세 (원문 행·추천 후보·확신도·관련 파일) |
| 증분 | POST | `/api/v1/review-clusters/{clusterId}/resolve` | - | 묶음 일괄 처리 (`APPROVE`, `OVERRIDE`/`CORRECT`, `NEW_STANDARD`/`REGISTER_NEW`, `EXCLUDE`) |
| 증분 | GET | `/api/v1/reviews` | `entityType`, `hrReason`, `employeeId`, `fileId`, `page`, `size` | 개별 검토 대기 목록 (`TEAM`·`PROJECT`·`CLIENT` 포함) |
| API-065 | GET | `/api/v1/decisions` | `status`, `entityType`, `method`, `employeeId`, `q`, `latestOnly`, `from`, `to`, `page`, `size` | 전사 정규화 판정 이력 목록 조회 |
| 증분 | GET | `/api/v1/decisions/{decisionId}` | - | 개별 판정 상세 조회 |
| 증분 | POST | `/api/v1/decisions/{decisionId}/reviews` | - | 개별 판정 검토·정정·신규 표준·제외·철회 (공식 프로젝트 관계 승인 포함) |
| 증분 | GET | `/api/v1/decisions/{decisionId}/history` | - | 판정 변경 이력 시간순 조회 |

## 표준 마스터 · 별칭 · 프로젝트 공식 관계 API

11종 표준 엔티티(`CLIENT`, `PROJECT`, `ROLE`, `SKILL`, `CERTIFICATION`, `TEAM`, `DOMAIN`, `JOB`, `JOB_GRADE`, `SKILLSET`, `MEMBER_SKILL`)를 관리합니다.

| ID | 메서드 | 경로 | 권한 | 주요 파라미터 | 설명 |
|---|---|---|---|---|---|
| API-009 | GET | `/api/v1/standard-entities` | 인증 전체 | `type`(필수), `q`, `page`, `size` | 표준 엔티티 검색 |
| API-010 | GET | `/api/v1/standard-entities/{type}/{standardId}` | 인증 전체 | - | 표준 엔티티 단건 상세 조회 |
| API-011 | POST | `/api/v1/standard-entities` | `HR` | - | 신규 표준 엔티티 등록 (`LookupKeys.makeKey()` 기반 이름·활성 별칭 중복 차단, 중복 시 409 `STANDARD_ENTITY_DUPLICATE` + `existingStandardId`·`existingName`) |
| API-012 | GET | `/api/v1/standard-entities/{type}/{standardId}/aliases` | `HR` | `activeOnly`(기본 `true`) | 표준 엔티티 별칭 목록 조회 |
| API-013 | POST | `/api/v1/standard-entities/{type}/{standardId}/aliases` | `HR` | - | 표준 엔티티 별칭 추가 |
| API-014 | DELETE | `/api/v1/aliases/{aliasId}` | `HR` | - | 별칭 비활성화 (소프트 삭제) |
| API-015 | GET | `/api/v1/projects/{projectId}/official-relations` | 인증 전체 | - | 프로젝트 공식 고객사·도메인·기술 스택 및 출처 근거 통합 조회 |
| API-016 | DELETE | `/api/v1/projects/{projectId}/official-relations/{relationType}/{relationId}` | `HR` | - | HR 승인 공식 프로젝트 관계 근거 1건 철회 (초기 SEED 관계는 403) |
| API-049 | GET | `/internal/api/v1/standards/export` | 내부 토큰 | - | AI 서버용 표준·별칭 전체 내보내기 (JWT 대신 `BE_STANDARDS_TOKEN` Bearer 검증) |

## 인증 API

허용 도메인(`ALLOWED_EMAIL_DOMAINS`, 기본값 `sk.com`) 이메일 회원가입과 이메일·비밀번호 로그인을 지원합니다.
로그인에 성공하면 Access 토큰(JWT, 30분)과 Refresh 토큰(14일)을 발급합니다.

| 메서드 | 경로 | 인증 | 설명 |
|---|---|---|---|
| POST | /api/v1/auth/signup | 없음 | 회원가입 `{email, password, name, role, employeeId?}` (role: PM, HR, TEAM_LEAD, EMPLOYEE) |
| POST | /api/v1/auth/login | 없음 | 로그인 `{email, password}` |
| GET | /api/v1/auth/slack/config | 없음 | Slack OIDC 로그인 설정 `{enabled, clientId, teamId}` |
| POST | /api/v1/auth/slack | 없음 | Slack OIDC 로그인 `{code, redirectUri, nonce}` (HR 사전 등록 활성 계정 전용) |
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

### Slack 로그인 연동 (프론트엔드)

HR이 `POST /api/v1/admin/users`로 미리 등록한 계정만 Slack으로 로그인할 수 있습니다.
첫 로그인 때 Slack 계정 이메일로 등록된 계정을 찾아 Slack 계정과 연결하고, 다음부터는 Slack 계정 ID로 바로 찾습니다.
응답은 이메일·비밀번호 로그인과 같은 `TokenResponse`라서 이후 토큰 저장·재발급 흐름은 그대로 씁니다.

1. `GET /api/v1/auth/slack/config` → `{enabled, clientId, teamId}`. `enabled=false`면 Slack 로그인 버튼을 숨깁니다.
2. `state`, `nonce`를 무작위로 만들어 보관하고 Slack 인가 화면을 엽니다.
   ```
   https://slack.com/openid/connect/authorize
     ?response_type=code
     &scope=openid%20email%20profile
     &client_id={clientId}
     &redirect_uri={redirectUri}
     &state={state}
     &nonce={nonce}
     &team={teamId}
   ```
3. Slack이 `{redirectUri}?code=...&state=...`로 돌려보내면 `state`가 보관한 값과 같은지 확인합니다.
4. `POST /api/v1/auth/slack` `{code, redirectUri, nonce}`로 토큰을 받습니다. `redirectUri`는 2번에서 쓴 값과 글자까지 같아야 합니다.

허용 `redirectUri`는 서버 `SLACK_ALLOWED_REDIRECT_URIS`와 Slack App의 **OAuth & Permissions → Redirect URLs** 양쪽에 똑같이 등록돼 있어야 합니다.
운영 기본값은 `https://p3-4.skala-ai.com/auth/slack/callback`, `http://localhost:5173/auth/slack/callback`입니다.

- **Electron 앱:** 인가 화면을 기본 브라우저로 엽니다. Slack이 브라우저를 `https://p3-4.skala-ai.com/auth/slack/callback?code=…&state=…`로 보내면
  서버 중계 페이지가 받은 쿼리를 그대로 붙여 `jevra://auth/slack/callback?code=…&state=…`로 앱을 엽니다(아래 표). 앱은 여기서 `code`·`state`를 꺼내 쓰고,
  `POST /api/v1/auth/slack`의 `redirectUri`는 그대로 `https://p3-4.skala-ai.com/auth/slack/callback`을 보냅니다.
- **웹 개발 서버(`localhost:5173`):** 클라이언트는 해시 라우터라서 `/auth/slack/callback`도 `index.html`이 열립니다. 앱이 처음 뜰 때 `window.location.pathname`·`search`에서 `code`·`state`를 읽어 처리하세요.

| 상태 | 의미 |
|---|---|
| 400 | 허용되지 않은 `redirectUri`, `nonce` 누락 |
| 401 | 잘못되거나 이미 쓴 `code`, Slack 이메일 미인증, `nonce` 불일치, 삭제(비활성)된 계정 |
| 403 | 허용되지 않은 워크스페이스, HR이 사전 등록하지 않은 이메일 |
| 409 | 해당 JevRA 계정이 이미 다른 Slack 계정과 연결됨 |
| 503 | 서버에 Slack 로그인이 설정되지 않음 (`SLACK_AUTH_ENABLED`, Client ID/Secret), Slack 인증 서버 연결 실패 |

#### 앱 딥링크 중계 페이지 (#179)

앱은 웹 화면이 없고 Slack은 콜백으로 HTTPS만 받아서, 브라우저가 여는 주소는 서버가 받아 `jevra://`로 넘깁니다. 둘 다 토큰 없이 열리는 HTML입니다.

| 브라우저가 여는 주소 (서버) | 넘기는 주소 (앱) |
|---|---|
| `GET /auth/slack/callback?{쿼리}` | `jevra://auth/slack/callback?{받은 쿼리 그대로}` |
| `GET /open/{화면 경로}` (예: `/open/hr/review`) | `jevra://open/{화면 경로}`. 경로가 `^/[A-Za-z0-9/_-]*$`가 아니면 400 |

페이지는 바로 `location.replace`로 넘기고, 안 열릴 때를 위한 [JevRA 열기] 버튼을 보여 줍니다. 응답에는 `Cache-Control: no-store`, `Referrer-Policy: no-referrer`, 해시 기반 CSP를 붙입니다.

### HR 사용자 관리 API

모두 HR 전용입니다 (다른 역할은 403).

| ID | 메서드 | 경로 | 설명 |
|---|---|---|---|
| - | POST | `/api/v1/admin/users` | Slack 로그인 전용 사용자 사전 등록 `{email, name, role, employeeId?, teamId?, jobId?, position?}` (비밀번호 없음, 이메일 도메인 제한 없음, `employeeId` 생략 시 `V201`~ 자동 발급) |
| API-061 | GET | `/api/v1/admin/users` | 활성 사용자 목록. `q`(이름·이메일·구성원 ID), `role`, `teamId`, `page`(기본 0), `size`(1~100, 기본 20) |
| API-062 | PATCH | `/api/v1/admin/users/{userId}` | `{role?, teamId?, jobId?, position?}` 부분 수정. 보내지 않은 칸은 그대로, 빈 문자열은 지정 해제 |
| API-063 | DELETE | `/api/v1/admin/users/{userId}` | 소프트 삭제 + Refresh 토큰 전체 폐기. 이미 삭제됐으면 그대로 204 |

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
3. Client의 권한별 화면 분기에 반영합니다.

현재는 한 사용자당 역할이 1개입니다. 한 사용자가 여러 역할을 가져야 하면 `user_roles` 테이블과 `roles` 클레임으로 구조를 바꿔야 합니다.

현재 서버 `POST /api/v1/auth/signup`은 요청의 `role` 필드를 받으며(데모·테스트용), 클라이언트(`JevRA-Client#83`)는 가입 시 기본 `EMPLOYEE`로 가입 후 HR이 `PATCH /api/v1/admin/users/{userId}`로 역할을 변경하는 흐름을 사용합니다.

## DB 마이그레이션 (Flyway)

서버 시작 시 Flyway가 `src/main/resources/db/migration/`의 마이그레이션(`V1`~`V12`)을 순서대로 적용합니다.
기존 RDS 테이블이 이미 있는 환경에서는 `baseline-on-migrate=true`, `baseline-version=1` 설정으로 `V1`을 baseline으로 기록한 뒤 `V2`부터 적용합니다.

| 버전 | 파일 | 내용 |
|---|---|---|
| V1 | `V1__auth_tables.sql` | 인증 기본 테이블 (`users`, `refresh_tokens`, `email_verifications`) |
| V2 | `V2__add_users_google_id.sql` | `users.google_id` 추가 |
| V3 | `V3__add_users_employee_id.sql` | `users.employee_id` 추가 |
| V4 | `V4__standard_master_org_alias.sql` | 표준 마스터(11종)·조직·별칭 테이블 |
| V5 | `V5__profile_file_and_processing_job.sql` | `profile_file`, `processing_job` |
| V6 | `V6__user_management.sql` | HR 사용자 관리 확장 |
| V7 | `V7__source_row_review_cluster_decision_log.sql` | 원문 행·묶음 검토·정규화 판정·변경 이력 |
| V8 | `V8__profile_submission.sql` | 팀원 경력 제출·팀장 검토 |
| V9 | `V9__confirmed_career_tables.sql` | 확정 경력 투영 테이블 (`project_participation` 등) |
| V10 | `V10__profile_file_submission_link.sql` | `profile_file` ↔ `profile_submission` 연결 |
| V11 | `V11__processing_job_graph_sync_tracking.sql` | `processing_job` Neo4j 그래프 동기화 추적 |
| V12 | `V12__drop_member_skill_catalog_skill_id.sql` | `member_skill_catalog.skill_id` 제거 (`MS###` 직접 매칭) |

- 기존 RDS에 Flyway를 최초 적용하기 전 `pg_dump` 백업을 수행하고, `V1` 기준 테이블(`users`, `refresh_tokens`, `email_verifications`)이 모두 존재하는지 확인합니다.

## 스코프 및 구현 기준 메모 (WBS)

- **`4.1.4` 운영 데이터 (배정·투입률·WBS·수요·HR 목표):** 별도 운영 시스템 원천 데이터가 없는 PoC 범위에 따라, **확정 프로젝트 참여 이력(`project_participation`)의 진행 여부(`is_current`)와 종료일 기반 가용성 추정**으로 대체 구현했습니다 (`GET /api/v1/availability/employees`, 챗봇 `available_staff`·`short_term_support`, `POST /api/v1/employees/search` `availability`).
- **`4.2.9` FE 배포 방식 (확정 반영 대기):** 현재 `JevRA-Infra` Ingress(`https://p3-4.skala-ai.com`)는 백엔드 `/api`·`/health`만 노출하며, `JevRA-Client`는 Electron(`app://jevra` CORS 기본 허용)과 웹 컨테이너(`Dockerfile`/`nginx.conf`) 구성을 병행 중입니다. 최종 배포 방식(Electron 데스크톱 앱 vs 웹 EKS/Ingress)은 팀 합의 확정 시 WBS·Notion에 함께 반영합니다.

