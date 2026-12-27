<div align="center">

<img width="160" alt="JevRA 로고" src="docs/media/logo.png" />

# JevRA Server

`경력을 저장하고 검토해, 권한 안에서 그래프로 잇다`

[![Java](https://img.shields.io/badge/Java-17-007396?logo=openjdk&logoColor=white)](https://openjdk.org/)
[![Spring Boot](https://img.shields.io/badge/Spring_Boot-4.1-6DB33F?logo=springboot&logoColor=white)](https://spring.io/projects/spring-boot)
[![PostgreSQL](https://img.shields.io/badge/PostgreSQL-Flyway-4169E1?logo=postgresql&logoColor=white)](https://www.postgresql.org/)
[![Neo4j](https://img.shields.io/badge/Neo4j-5-4581C3?logo=neo4j&logoColor=white)](https://neo4j.com/)
[![Docker](https://img.shields.io/badge/Docker-Image-2496ED?logo=docker&logoColor=white)](https://www.docker.com/)

[🤖 AI](https://github.com/4vanna/JevRA-AI) · [📂 프론트엔드](https://github.com/4vanna/JevRA-Client) · [☸️ 인프라 · Cypher 시드](https://github.com/4vanna/JevRA-Infra-Public) · [📘 API 상세](docs/api.md) · [🗂️ ERD](docs/erd/jevra-erd-v3.png)

</div>

<br />

## 프로젝트 소개

경력 파일을 받아 **AI 정규화 → HR 검토 → 확정 경력 DB·Neo4j 반영**까지 이어 주고, 화면·챗봇이 쓰는 조회 API를 **역할별 조회 범위** 안에서 제공하는 Spring Boot 서버입니다.

배포된 서버에서는 기존 계정으로 바로 검색할 수 있습니다. [서버 접속 · Postman 예제](#서버-접속) · [백엔드 로컬 실행](#백엔드-로컬-실행)

| 문제 | 해결 |
| --- | --- |
| 경력 제출 · 팀장 승인 · AI 정규화 · HR 검토가 따로 놀면 반영 상태를 알 수 없음 | 제출 → 승인 → 비동기 정규화 → 검토 → 확정 반영을 **상태값으로 추적** |
| 자동 확정과 HR 검토 항목이 섞인 파일을 일부만 반영하면 경력이 어긋남 | 파일의 **검토 대기가 0건이 될 때** 확정 경력 DB·그래프에 함께 반영 |
| 팀장·직원이 볼 수 없는 직원이 그래프·검색·챗봇으로 새어 나감 | `ProfileAccessScope` 하나로 **모든 조회 API에 같은 범위** 적용 |
| 같은 기술·고객사가 다른 이름으로 쌓임 | **표준 마스터 11종 · 별칭** 관리, 변경 시 AI에 갱신 통지 |

| 저장소 | 담당 |
| --- | --- |
| **JevRA Server (이 저장소)** | API · 인증·권한 · RDS(PostgreSQL)·Neo4j 저장 · 경력 파일 · Slack 알림 |
| [AI](https://github.com/4vanna/JevRA-AI) | 정규화 · 챗봇 에이전트 (클러스터 내부 `ai:8000`) |
| [프론트엔드](https://github.com/4vanna/JevRA-Client) | Electron 앱 화면 |
| [인프라 · Cypher 시드](https://github.com/4vanna/JevRA-Infra-Public) | EKS 공용 리소스(Ingress · Neo4j StatefulSet) · 풀스택 Compose · 단독 Neo4j 시드 ([배포 아키텍처](#배포-아키텍처-aws-eks) 참고) |

<br />

## 핵심 기능

### 1. 경력 제출 · 팀장 검토

```text
구성원 제출 ─→ 팀장 검토 ─(보완 요청)→ 재제출
                  └─(승인)→ profile_file · processing_job 생성 → AI 정규화 (비동기, 202)
```

| 항목 | 내용 |
| --- | --- |
| 입력 | 경력 Markdown (템플릿 폼 또는 파일, 단일 1MB · 요청 2MB) |
| 비교 | 팀장은 제출본과 기존 활성 승인본을 비교해 보완 요청 또는 승인 |
| HR 직접 업로드 | `POST /api/v1/profile-files` (HR 전용) |
| 원본 저장 | `local` 또는 **S3** (배포는 IRSA, 액세스 키 없음) |

관련 구현: [경력 제출](src/main/java/com/jevra/server/profile/ProfileSubmissionService.java) · [팀장 검토](src/main/java/com/jevra/server/profile/TeamLeadSubmissionService.java) · [원본 저장소](src/main/java/com/jevra/server/profile/storage)

### 2. AI 정규화 연동 · 확정 반영

| 정규화 결과 | 확정 경력 DB·그래프 반영 |
| --- | --- |
| HR 검토 0건 (`COMPLETED`) | 같은 트랜잭션에서 확정 경력 투영 → 커밋 후 Neo4j 동기화 |
| 자동 확정 + HR 검토 섞임 | 검토 대기가 모두 끝날 때까지 자동 확정 항목도 대기 |
| 마지막 HR 검토 완료 | 자동 확정·HR 확정 항목 투영 → Neo4j 동기화 (제외 항목은 반영 안 함) |

| 실패 처리 | 내용 |
| --- | --- |
| AI 호출 | 연결 5초 · 응답 30초 · 자동 재시도 1회 · 전용 풀(4개, 대기 100) |
| 멈춘 작업 | 60초마다 만료된 작업을 찾아 재시도 또는 실패 처리 |
| 그래프만 실패 | 확정 경력 DB는 유지 → `graph-sync-retries`로 그래프만 재시도 |
| 재투영 | AI 재호출 없이 확정 경력·Neo4j 다시 만들기 (`reproject`) |

관련 구현: [정규화 요청](src/main/java/com/jevra/server/profile/ProfileNormalizationService.java) · [확정 투영](src/main/java/com/jevra/server/review/ConfirmedCareerProjector.java) · [그래프 동기화](src/main/java/com/jevra/server/graph/GraphSyncService.java)

### 3. HR 정규화 검토 · 표준 마스터

| 항목 | 내용 |
| --- | --- |
| 묶음 검토 | 같은 표기를 묶어 일괄 처리 (승인 · 정정 · 신규 표준 · 제외) |
| 개별 검토 | 판정 1건 검토·정정·철회 · 변경 이력 시간순 조회 |
| 표준 마스터 | 11종 (`CLIENT` `PROJECT` `ROLE` `SKILL` `CERTIFICATION` `TEAM` `DOMAIN` `JOB` `JOB_GRADE` `SKILLSET` `MEMBER_SKILL`) |
| 중복 차단 | 이름·활성 별칭을 비교 키(`LookupKeys`)로 검사 → 409 + 기존 표준 안내 |
| AI 연동 | HR 확정 결과 통지 → AI 별칭 저장 · 표준 변경 시 AI 갱신 통지 · AI용 표준 내보내기(내부 토큰) |

관련 구현: [HR 검토](src/main/java/com/jevra/server/review/HrReviewService.java) · [표준](src/main/java/com/jevra/server/standard) · [seed](src/main/resources/seed/standard.yml)

### 4. 지식 그래프 · 챗봇 중계

| 항목 | 내용 |
| --- | --- |
| 노드 · 관계 | `EMPLOYEE` `PROJECT` `SKILL` `CLIENT` · `PARTICIPATED_IN` `HAS_SKILL` `FOR_CLIENT` `WORKED_WITH` |
| 직원 속성 | 직무 · 직무등급 · 스킬셋 · 자격증 · 현재 팀은 노드가 아닌 `EMPLOYEE` 속성 |
| 그래프 API | 개요(점 구름 · 60초 캐시) · 노드 상세 · 이웃 확장(커서) · 중심 노드 조회 |
| 챗봇 | `POST /api/v1/chat` → 사용자 토큰과 함께 AI에 전달 → AI 답변 pass-through (그래프 비면 서버가 보강) |
| 검색 목적 | 사람 찾기 · 비슷한 경험 · 프로젝트 점검 · 단기 지원 · 투입 가능 인력 · 성장 확인 · 기술 분포 |

```text
앱 ─ POST /api/v1/chat ─→ Server ─ Bearer(사용자 토큰) ─→ AI 에이전트
                            │                              │ search_people 등
                            │ ←──── 직원 검색 · 근거 조회 ────┘ (같은 조회 범위)
                            └─→ answer · clarify · notice
```

관련 구현: [챗봇](src/main/java/com/jevra/server/chat/ChatService.java) · [그래프 조회](src/main/java/com/jevra/server/service) · [Cypher](src/main/resources/cypher)

### 5. 인증 · 역할별 조회 범위

| 항목 | 내용 |
| --- | --- |
| 로그인 | 이메일·비밀번호 (허용 도메인) · Slack OIDC (HR 사전 등록 계정만, `nonce` 검사) |
| 토큰 | Access JWT 30분 · Refresh 14일 1회용 (재사용 감지 시 전체 폐기) |
| 역할 | `HR` · `PM` · `TEAM_LEAD` · `EMPLOYEE` (`@PreAuthorize`) |
| 딥링크 | `/auth/slack/callback` · `/open/**` → `jevra://`로 앱 열기 |

| 역할 | 볼 수 있는 직원 |
| --- | --- |
| `HR` · `PM` | 전사 |
| `TEAM_LEAD` | 본인이 팀장인 팀의 현재 팀원 + 본인 |
| `EMPLOYEE` | 본인 |

- 범위 밖 직원은 목록·그래프·검색·근거에서 빠지고, 직접 열면 403
- 역할 4종 × 주요 API 권한은 `AccessScopeMatrixTests`로 확인

관련 구현: [조회 범위](src/main/java/com/jevra/server/profile/ProfileAccessScope.java) · [인증](src/main/java/com/jevra/server/auth) · [보안 설정](src/main/java/com/jevra/server/config)

### 6. Slack 알림

| 알림 | 대상 | 시점 |
| --- | --- | --- |
| HR 검토 대기 | HR 채널 | 정규화 결과가 검토 필요로 저장된 직후 (비동기) |
| 프로젝트 종료 | 팀장 DM | 매일 09:00 KST |
| 경력 갱신 요청 | 사원 DM | 매일 09:00 KST (제출 대기 중이면 건너뜀) |

- 버튼은 서버 중계 페이지(`/open/...`)를 열고 앱으로 이동
- 발송 이력(`slack_notification_log`)으로 중복 발송 방지

관련 구현: [알림](src/main/java/com/jevra/server/notification/SlackNotificationService.java)

### 7. API

| 구분 | 주요 주소 |
| --- | --- |
| 상태 | `GET /health` |
| 인증 | `/api/v1/auth/*` · `GET /api/v1/users/me` · `/api/v1/admin/users` (HR) |
| 경력 | `/api/v1/profile-submissions` · `/api/v1/team-lead/profile-submissions` · `/api/v1/profile-files` |
| 검토 · 표준 | `/api/v1/review-clusters` · `/api/v1/reviews` · `/api/v1/decisions` · `/api/v1/standard-entities` |
| 조회 | `/api/v1/employees` · `/api/v1/availability/employees` · `/api/v1/graph` · `/api/v1/evidence` |
| 챗봇 | `POST /api/v1/chat` |
| 내부 | `GET /internal/api/v1/standards/export` (AI 전용, 정적 토큰) |

전체 명세: [API 상세](docs/api.md) · Swagger: `SWAGGER_ENABLED=true` 일 때 `/swagger-ui.html`

<br />

## 기술적으로 신경 쓴 부분

<details>
<summary><b>[정합성] 파일 단위 확정 반영 · 트랜잭션 후 그래프 동기화</b></summary>
<br />

| | 내용 |
| --- | --- |
| 문제 | 100건 중 98건만 먼저 반영하면 경력이 반쪽으로 보이고, DB와 그래프가 서로 다른 상태가 됨 |
| 해결 | 검토 대기 0건일 때만 투영 · 투영은 상태 전이와 같은 트랜잭션 · Neo4j는 **커밋 후** 실행 |
| 그래프 동기화 | 직원 1명 = 트랜잭션 1개 · 옛 관계를 지우고 다시 넣어 여러 번 실행해도 중복·잔여 없음 |
| 결과 | 그래프만 실패해도 확정 DB는 유지 · 상태(`graph-sync`)로 확인 후 그래프만 재시도 |

</details>

<details>
<summary><b>[권한] 조회 범위를 한 곳에서</b></summary>
<br />

| | 내용 |
| --- | --- |
| 문제 | API마다 범위를 따로 구현하면 그래프 이웃 수·`degree`·챗봇 근거 같은 간접 경로로 정보가 샘 |
| 해결 | `ProfileAccessScope`를 프로필·그래프·검색·챗봇 전부에서 사용 · 범위 계산은 소속 이력(`organization_membership`) 기준 |
| 세부 | 성장 비교에서 범위 밖 보유자는 이름 없이 `years`(1년 단위)·`level`만, 순서는 섞음 |
| 확인 | 역할 4종 × 주요 API 매트릭스 테스트 (`AccessScopeMatrixTests`) |

</details>

<details>
<summary><b>[인증] Refresh 토큰 재사용 감지 · Slack OIDC</b></summary>
<br />

| | 내용 |
| --- | --- |
| Refresh | 1회용 · 이미 쓴 토큰이 다시 오면 탈취로 보고 그 사용자 토큰 전체 폐기 |
| 계정 상태 | 삭제된 계정은 남은 Access 토큰으로도 401 · 강등된 HR은 DB 확인으로 즉시 403 |
| Slack | `nonce`·워크스페이스·허용 `redirectUri` 검사 · HR이 미리 등록한 이메일만 연결 |
| 중계 페이지 | `Cache-Control: no-store` · `Referrer-Policy: no-referrer` · 해시 기반 CSP · 경로 패턴 검사 |

</details>

<details>
<summary><b>[비동기] AI 정규화 요청 관리</b></summary>
<br />

| | 내용 |
| --- | --- |
| 문제 | 승인 요청 안에서 AI 응답(최대 30초)을 기다리면 화면이 멈추고, 서버 재시작 시 작업이 사라짐 |
| 해결 | 승인은 202로 바로 응답 · 전용 풀에서 AI 호출 · `processing_job`에 단계·오류·재시도 횟수 기록 |
| 복구 | 60초 주기 sweep으로 만료 작업 재시도 · 재처리 가능 여부(`retryable`)를 화면에 전달 |
| 개발 | `AI_NORMALIZE_MODE=mock`으로 AI 없이 흐름 확인 (`fixtures/ai/`) |

</details>

<details>
<summary><b>[운영] DB 마이그레이션 · 배포</b></summary>
<br />

| | 내용 |
| --- | --- |
| 스키마 | Flyway `V1`~`V14` · 기존 RDS는 `V1`을 baseline으로 기록 후 `V2`부터 적용 |
| 테스트 | Testcontainers PostgreSQL(pgvector)로 마이그레이션까지 함께 검증 |
| 이미지 | 멀티 스테이지 · 레이어 분리 · 비루트 사용자(`app`) 실행 |
| 배포 | `deploy.yml` (OIDC → ECR → `k8s/backend.yaml` apply → rollout 확인, 클러스터 아카이브 이후 `workflow_dispatch` 수동 전환) |
| Secret | `rds-credentials` · `db-secret` · `jwt-secret` · `slack-secret`는 포털에서 생성 (Git에 없음) |

</details>

<br />

## 기술 스택

| 구분 | 기술 |
| --- | --- |
| Core | Java 17 · Spring Boot 4.1 (Web MVC · JDBC · Validation) |
| Security | Spring Security · OAuth2 Resource Server (JWT) · Slack OIDC |
| Data | PostgreSQL (Amazon RDS) · Flyway · Neo4j (Spring Data Neo4j · Cypher) · Amazon S3 |
| Docs | springdoc-openapi (Swagger UI) |
| Quality | JUnit 5 · Testcontainers (PostgreSQL · Neo4j) |
| Infra / Collaboration | Docker · AWS EKS · Amazon ECR · GitHub Actions (PR 빌드·배포·Jira 연동) |

<br />

## 배포 아키텍처 (AWS EKS)

인프라 원본 운영 저장소는 보안상 비공개로 유지하며, 정제된 매니페스트·풀스택 Compose·단독 Neo4j 시드는 [JevRA-Infra-Public](https://github.com/4vanna/JevRA-Infra-Public)에 공개되어 있습니다. 실제 클러스터 배포 구조와 경계는 아래와 같습니다.

```text
          허용 네트워크 IP 화이트리스트 · TLS 종료 (NGINX Ingress)
                                │
                      public-nginx Ingress
         ┌──────────────────────┼──────────────────────────┐
         │ /                    │ /api · /health           │ /swagger-ui · /v3/api-docs
         │                      │ /auth/slack/callback     │ (BE HTTP Basic Auth)
         ▼                      │ /open                    │
     landing:80                 ▼                          ▼
   (안내 랜딩 페이지)       backend:8080 ◀─────────────────┘
                                │
             ┌──────────────────┼──────────────────┬──────────────────┐
             ▼                  ▼                  ▼                  ▼
         ai:8000           neo4j:7687        RDS (PostgreSQL)   Amazon S3 (IRSA)
       (ClusterIP)       (StatefulSet,       (Private Subnet,    (경력 MD 원본,
       외부 미노출)        gp3 PVC 5Gi)        Flyway V1~V14)     장기 키 없음)
```

| 영역 | 설계 원칙 |
| --- | --- |
| **배포 경계 분리** | 공용 리소스(Ingress · Neo4j StatefulSet)와 앱 Deployment(`k8s/backend.yaml`, `JevRA-AI/k8s/ai.yaml`)를 분리해 각 저장소가 자신의 서비스만 롤아웃 |
| **키 없는 배포 (OIDC)** | GitHub Actions OIDC로 AWS 배포 역할을 임시 위임받아 ECR 빌드·푸시 후 EKS에 적용 (장기 AWS Access Key 미저장) |
| **최소 노출 · 인증** | AI(`ai:8000`)와 Neo4j(`neo4j:7687`)는 클러스터 내부 전용(`ClusterIP`), RDS는 프라이빗 서브넷, Swagger는 DB 활성 계정 기반 HTTP Basic Auth로 보호 |
| **시크릿 격리** | `rds-credentials` · `db-secret` · `jwt-secret` · `slack-secret`는 클러스터에서만 관리하며 Git에 커밋하지 않음 |
| **아카이브 상태** | 운영 클러스터 종료 이후 불필요한 실패를 막기 위해 [`deploy.yml`](.github/workflows/deploy.yml)은 수동 실행(`workflow_dispatch`)으로 전환 |

<br />

## 폴더 구조

```text
JevRA-Server/
├─ src/main/java/com/jevra/server/
│  ├─ auth/           # 로그인 · 토큰 · Slack OIDC · 딥링크 중계
│  ├─ user/           # 계정 · 역할 · HR 사용자 관리
│  ├─ profile/        # 경력 제출 · 팀장 검토 · 경력 파일 · 정규화 요청 · 조회 범위 · 원본 저장소
│  ├─ review/         # HR 검토 · 확정 경력 투영 · 그래프 동기화 훅
│  ├─ standard/       # 표준 마스터 11종 · 별칭 · 공식 프로젝트 관계 · AI 내보내기
│  ├─ employee/       # 직원 목록 · 통합 프로필 · 검색 · 투입 가능 인력
│  ├─ chat/           # 챗봇 중계 · 후보 순위
│  ├─ ai/             # AI 정규화·챗봇 클라이언트 (real · mock)
│  ├─ graph/          # Neo4j 동기화 · 적재 도구(load/)
│  ├─ notification/   # Slack 알림
│  ├─ controller/ service/ repository/ dto/   # 그래프 조회·검색
│  ├─ common/         # 예외 처리 · 헬스체크
│  └─ config/         # 보안 · CORS · Swagger · DB
├─ src/main/resources/
│  ├─ db/migration/   # Flyway SQL (V1~V14)
│  ├─ cypher/         # Neo4j 쿼리
│  ├─ seed/           # standard.yml (표준 마스터 seed)
│  └─ fixtures/ai/    # AI mock 응답
├─ src/test/          # 단위 · 통합 테스트 (Testcontainers)
├─ docs/              # API 상세 · 설정 · ERD
├─ k8s/backend.yaml   # 쿠버네티스 배포
├─ postgres/init/     # 로컬 PostgreSQL 초기화 (pgvector 확장)
├─ compose.yaml       # 로컬 DB 실행 (PostgreSQL 17 · Neo4j 5.26)
├─ .env.example       # 로컬 실행 환경 변수 예시
├─ .github/           # 워크플로 · 이슈·PR 템플릿 · Git 규칙
├─ Dockerfile
└─ build.gradle
```

<br />

## Getting Started

### 서버 접속

| 사용할 환경 | API 기본 주소 (`baseUrl`) | 준비 |
| --- | --- | --- |
| 배포 서버 예시 | `https://api.example.com` | 운영 클러스터 Ingress · 등록된 JevRA 계정 |
| 백엔드 로컬 개발 | `http://localhost:8080` | 아래 [백엔드 로컬 실행](#백엔드-로컬-실행) |
| AI · 프론트엔드 연동 | `http://localhost:8080` (BE) / `http://localhost:8000` (AI) / `http://localhost:5173` (FE) | 각 저장소 README 순서대로 실행 ([AI](https://github.com/4vanna/JevRA-AI#getting-started) · [프론트엔드](https://github.com/4vanna/JevRA-Client#getting-started)) |

**배포 서버를 이용할 때는 설치나 샘플 적재가 필요 없습니다.** 로그인한 계정의 권한으로 그 서버에 저장된 경력을 검색합니다.

Postman 환경에 `baseUrl`과 기존 계정의 `email`, `password`를 설정합니다. 두 POST 요청의 본문 형식은 **Body → raw → JSON**입니다.

1. **연결 확인** — `GET {{baseUrl}}/health`가 `200 {"status":"ok"}`를 반환하면 서버가 HTTP 요청에 응답하는 상태입니다.
2. **로그인** — `POST {{baseUrl}}/api/v1/auth/login`에 다음 본문을 보내고 응답의 `accessToken`을 복사합니다.

   ```json
   {"email":"{{email}}","password":"{{password}}"}
   ```

3. **직원 검색** — `POST {{baseUrl}}/api/v1/employees/search`의 **Authorization → Bearer Token**에 복사한 값을 붙여 넣습니다. 아래 본문은 Docker(`MS022`) 보유자를 검색합니다.

   ```json
   {"filters":{"memberSkillIds":["MS022"]},"target":{}}
   ```

`items`에 조건과 조회 권한에 맞는 직원이 나옵니다. 기술 조건 없이 조회하려면 `{"filters":{},"target":{}}`를 보냅니다. 새 로컬 DB는 배포 서버와 별개이므로 경력을 등록하기 전에는 기술 검색 결과가 비어 있습니다.

### 백엔드 로컬 실행

JDK 17과 Docker Compose를 준비합니다. 모든 명령은 **Server 저장소 루트**에서 단독으로 실행할 수 있습니다.

1. 환경 파일을 준비합니다. 이미 파일이 있으면 기존 설정을 사용합니다.

   ```bash
   cp -n .env.example .env
   ```

   `.env`에 `POSTGRES_DB`, `POSTGRES_USER`, `POSTGRES_PASSWORD`, `NEO4J_PASSWORD`(8자 이상), `JWT_SECRET`(32바이트 이상)을 설정합니다. 서명 키는 `openssl rand -hex 32`로 생성할 수 있습니다. 아래에서 셸로 읽으므로 공백이나 `$`가 포함된 값은 작은따옴표로 감쌉니다.

2. DB(PostgreSQL + Neo4j)를 시작하고 같은 설정으로 서버를 실행합니다. Gradle은 `.env`를 자동으로 읽지 않습니다.

   ```bash
   docker compose up -d --wait postgres neo4j
   . ./.env
   export SPRING_DATASOURCE_URL="jdbc:postgresql://localhost:5432/${POSTGRES_DB}"
   export PGUSER="$POSTGRES_USER" PGPASSWORD="$POSTGRES_PASSWORD"
   export NEO4J_URI=bolt://localhost:7687 NEO4J_PASSWORD JWT_SECRET ALLOWED_EMAIL_DOMAINS
   ./gradlew bootRun
   ```

3. 다른 터미널에서 `curl -fsS http://localhost:8080/health`로 확인합니다. 기동 시 Flyway가 스키마를 적용하고 기본 설정에서 표준 마스터를 채웁니다. Neo4j Browser는 `http://localhost:7474`에서 확인할 수 있으며, 빌드와 테스트는 Docker를 실행한 상태에서 `./gradlew clean build`로 확인할 수 있습니다.

### 선택 사항 · 빈 로컬 DB에서 샘플 검색

최초 적재에는 이 저장소의 `compose.yaml`로 시작한 빈 로컬 DB를 사용합니다. 배치는 PostgreSQL의 샘플 허용 설정(`jevra.allow_sample_load=on`)과 Neo4j 주소를 확인합니다. 경력을 직접 등록하거나 이미 데이터가 있는 서버를 사용한다면 이 단계는 건너뜁니다. 로컬에서 같은 검색 결과를 재현하고 싶을 때만 [가상 직원 명단·경력 원문·저장된 AI 응답](src/main/resources/sample-data)을 적재합니다. 배치는 HR 업로드와 같은 경로로 PostgreSQL에 확정 경력을 저장하고 Neo4j에 관계를 반영합니다. 외부 AI 키는 필요 없습니다.

`.env`에 `SAMPLE_HR_PASSWORD`(8자 이상, UTF-8 기준 최대 72바이트)를 지정합니다. 위에서 실행한 `bootRun`을 `Ctrl+C`로 종료한 뒤, DB 접속 정보를 내보낸 같은 셸과 디렉터리에서 실행합니다.

```bash
. ./.env
SAMPLE_HR_PASSWORD="$SAMPLE_HR_PASSWORD" ./gradlew loadSampleData
./gradlew bootRun
```

빈 DB 기준으로 직원 10명, 프로젝트 참여 23건, 보유 기술 67건이 생깁니다. 로컬 계정 `sample-hr@sk.com`과 지정한 비밀번호로 위 Postman 예제를 실행하면 Docker 보유자 **4명**(`V026`, `V058`, `V460`, `V473`)이 조회됩니다. 같은 DB와 원문 저장 경로로 다시 적재하면 신규 업로드는 0건입니다.

로컬 DB와 데이터를 정리하려면 `docker compose down`(볼륨 유지) 또는 `docker compose down -v`(볼륨 삭제)를 사용합니다. 자연어 챗봇과 새 경력 정규화에 쓰는 AI 키 설정은 [AI 저장소의 실행 안내](https://github.com/4vanna/JevRA-AI#외부-유료-ai-api)를 참고하세요.

#### 직원 명단만 가져오기

`loadEmployees`는 AI 전처리 결과의 사번과 이름을 PostgreSQL에 저장합니다. AI 저장소에서 가상 환경에 `requirements.txt`의 의존성을 설치한 뒤 아래 명령을 실행합니다.

```bash
# JevRA-AI 루트에서
python -m src.preprocess.run data/generated/*.md --out out
```

Flyway가 `employee` 테이블을 만든 뒤 Server 루트에서 같은 DB 설정으로 `./gradlew loadEmployees`를 실행합니다. AI 저장소가 기본 경로와 다르면 `./gradlew loadEmployees --args=/path/to/JevRA-AI`로 지정합니다. 그래프 적재·비교는 `./gradlew loadGraph`, 빈 Neo4j에 정답지를 넣는 검증은 `./gradlew loadGraphGold`를 사용합니다. 직원의 기술 검색에는 PostgreSQL에 저장된 확정 경력이 필요합니다.

### 환경 변수

| 변수 | 구분 | 용도 |
| --- | --- | --- |
| `SPRING_DATASOURCE_URL` | 필수 | PostgreSQL JDBC 주소 |
| `PGUSER` · `PGPASSWORD` | 필수 | PostgreSQL 계정 |
| `NEO4J_PASSWORD` | 필수 | Neo4j 계정 비밀번호. `NEO4J_URI` 기본값은 `bolt://localhost:7687` |
| `JWT_SECRET` | 필수 | Access 토큰 서명 키 (32바이트 이상) |
| `SAMPLE_HR_PASSWORD` | 샘플 배치 | 로컬 시연용 HR 계정을 처음 만들 때 사용할 비밀번호 |
| `AI_SERVER_URL` | 선택 | AI 서버 주소. 기본값은 `http://localhost:8000` |
| `AI_NORMALIZE_MODE` | 선택 | `real`(기본) 또는 `mock`(고정 응답으로 정규화 시험) |
| `SWAGGER_ENABLED` | 선택 | `true`이면 `/swagger-ui.html` 활성화 |

외부 유료 AI는 AI 서버에서 호출합니다. 경력 정규화와 후보 평가에는 [Jev (TypeSafe AI)](https://typesafe.ai), 질문 해석과 대체 판정에는 [OpenAI API](https://platform.openai.com)를 사용합니다. 키별 용도와 설정은 [AI 저장소의 실행 안내](https://github.com/4vanna/JevRA-AI#외부-유료-ai-api)에 있습니다.

Slack, S3, CORS, 내부 토큰은 [전체 환경 설정](docs/configuration.md)에서 확인할 수 있습니다.

### Docker 이미지 단독 실행

로컬 DB를 시작하고 접속 정보를 내보낸 셸에서 실행합니다. 이 예제의 API 주소는 `http://localhost:8083`입니다.

```bash
docker build -t jevra-be:local .
docker run -d --name jevra-be-check -p 8083:8080 \
  --add-host=host.docker.internal:host-gateway \
  -e SPRING_DATASOURCE_URL="jdbc:postgresql://host.docker.internal:5432/${POSTGRES_DB}" \
  -e PGUSER -e PGPASSWORD \
  -e NEO4J_URI=bolt://host.docker.internal:7687 -e NEO4J_PASSWORD \
  -e JWT_SECRET jevra-be:local
```

기동 후 `curl -fsS http://localhost:8083/health`로 확인하고, 종료하려면 `docker stop jevra-be-check && docker rm jevra-be-check`를 실행합니다.

| 기타 | 내용 |
| --- | --- |
| PR 검사 | `develop`·`main` 대상 PR마다 `./gradlew build` |
| 배포 | 수동 실행(`workflow_dispatch`, 과거 `main` 머지 자동 배포) → ECR 이미지 → EKS `backend` Deployment |

<br />

## Team JevRA

| 담당 | 내용 |
| --- | --- |
| 경력·검토 | 경력 제출·팀장 검토 · AI 정규화 연동 · HR 검토 · 확정 반영 |
| 그래프·조회 | Neo4j 동기화 · 그래프·검색 API · 챗봇 중계 |
| 인증·운영 | 인증·권한 · Slack 알림 · 배포 |

<!-- 팀원 이름·역할·개발 기간은 확인된 정보로 추가합니다. -->

| 문서 | 링크 |
| --- | --- |
| API | [API 상세](docs/api.md) · [설정·환경 변수](docs/configuration.md) |
| 데이터 | [ERD](docs/erd/jevra-erd-v3.png) · [테이블 설명](docs/erd/jevra-erd-v3-테이블-한국어설명.md) · [standard.yml ↔ DB](docs/erd/standard-yml-db-mapping.md) |
| 협업 | [Git 규칙](.github/GIT_FLOW.md) |
