# JevRA v3.4 ERD 항목별 컬럼·타입 검토서

- **기준 스키마:** [`jevra-erd-v3.dbml`](./jevra-erd-v3.dbml) (43 Tables · 97 References · PostgreSQL 16)
- **작성일:** 2026-11-25
- **목적:** 테이블·컬럼별 유지/수정/삭제 여부와 데이터 타입·제약 선정 근거를 한눈에 검토하기 위한 체크리스트

---

## 0. PostgreSQL 16 공통 타입·제약 선정 원칙

| 타입 | 사용 대상 | 선정 이유 |
| --- | --- | --- |
| **`bigint` (increment)** | `users.id`, `refresh_tokens.id` | 서비스 내부에서 자동 발급하는 순차 PK. `int`(21억) 대비 오버플로 여지가 없고 Spring/JPA `Long`과 1:1 매핑됨 |
| **`text` (PK/FK)** | 표준 마스터 ID(`P0001`, `S001`, `MS001`, `SS01`, `T001` 등), 업무 레코드 ID(`UUID`/`ULID` 등) | `standard.yml`의 외부 코드 체계(`^P[0-9]{4,}$`, `^MS[0-9]{3,}$`, `^SS[0-9]{2,}$` 등)를 그대로 PK로 쓰며, Neo4j 노드 ID와 문자열로 1:1 동기화하기 위함. PostgreSQL에서 `text`와 `varchar`는 내부 저장/성능이 완전히 동일하며 길이 변경 DDL 부담이 없음 |
| **`text` (일반 문자열)** | 프로젝트명, 고객사명, 저장 경로, 문장형 설명(`achievement`, `reason`, `sentence`, `description`) | 최대 길이를 미리 자르면 실제 경력기술서·YAML 적재 시 `value too long` 오류 위험이 커서 무제한 `text` 사용 |
| **`varchar(N)` + `CHECK`** | 코드/Enum 성격 컬럼(`role`, `status`, `method`, `source_kind`, `relation_type`, `proficiency`, `assignment_status` 등), `email(255)`, `password_hash(100)`, `sha256/token_hash(64)` | 허용 값 집합이나 규격 길이가 명확함 (SHA-256 hex = 64자, BCrypt 해시 = 60자 → 여유분 100자, 이메일 표준 255자). 코드/Enum 컬럼은 길이 제한만으로 값 오기입을 막을 수 없으므로 **PostgreSQL DDL에서 `CHECK (col IN (...))` 제약으로 허용 값을 강제**함 |
| **`char(7)`** | `YYYY-MM` 월 단위 문자열 (`contract_start_month`, `start_month` 등) | `standard.yml` 원본이 월 단위(`2024-03`) 고정 7자리이며, 일(day)이 없는 값에 임의로 `-01`을 붙이면 실제 일자와 혼동될 수 있어 구분 |
| **`date`** | 일 단위 날짜 (`start_date`, `end_date`, `acquired_date`, `award_date`, `granted_date`) | 기간 겹침 비교, `end_date` 잔여일 계산, 정렬·범위 인덱스에 최적 (시간대 불필요) |
| **`timestamptz`** | 감사·인증·타임아웃 시각 (`created_at`, `updated_at`, `expires_at`, `uploaded_at`, `deadline_at`, `started_at`, `finished_at`) | PostgreSQL 권장 표준. UTC 기준으로 저장하고 조회 시 세션 타임존(KST 등)으로 자동 변환되어 서버/로컬 시간대 불일치 방지 |
| **`smallint`** | 연도 (`team.from_year`, `team.to_year`) | `standard.yml` 원본이 정수 연도(`2020`, `2025`). 2바이트(-32768~32767)로 충분 |
| **`int`** | 횟수·순서·개월·레벨·인원수 (`attempts`, `version`, `sort_order`, `level`, `career_months`, `project_year`, `required_headcount`, `graph_*_revision`) | 표준 4바이트 정수. Java `Integer`/`int`와 직결 |
| **`numeric(p, s)`** | 연차(`numeric(4,1)`), 신뢰도(`numeric(5,4)`), 가중치(`numeric(4,3)`) | `float`/`double`의 부동소수점 반올림 오차(예: `0.30000000000000004`) 없이 정확한 십진수 저장 (예: `12.5`년, `0.9850`, `0.850`) |
| **`boolean`** | 상태 플래그 (`is_active`, `revoked`, `is_current`, `is_primary`, `is_internal`, `is_ongoing`, `is_latest`, `verified`, `failure_retryable`) | 1바이트 진리값. 조건 필터·부분 고유 인덱스(`WHERE is_latest = true`, `WHERE is_active = true`)에 유리 |
| **`jsonb`** | 가변 구조 배열·근거·집계 객체 (`korean_names`, `cells`, `candidate_ids`, `evidence`, `usage_metrics`) | PostgreSQL 이진 JSON. 스키마 변경 없이 배열/근거 메타데이터 저장 가능하며 GIN 인덱스로 검색 가능 |

> **v3.3 주요 반영 사항 (2026-11-25 AI 파트 `JEV-87` 요청 + BE 리뷰 통합 반영)**
> 1. **JEV-87 정규화 판정 대상 11종 확대 반영:** `client`, `project`, `role`, `skill`, `certification_master` 외에 `team`, `domain`, `job`, `job_grade`, `skillset`, `member_skill_catalog`까지 11종 전체를 🔴 Jev 정규화 판정 대상으로 정렬하고, `organization_membership.decision_id`, `project_domain.decision_id`, `employee_job_skillset.decision_id`, `employee_skill.decision_id` 연결.
> 2. **보유기술 MS ID (`MS001~MS162`) 개편 & 표준 `skill` 연결:** `member_skill_catalog`의 PK를 `id` (`^MS[0-9]{3,}$`)로 변경하고 `(skill_name, tech_category_id)`는 UNIQUE 인덱스로 유지. `member_skill_catalog.skill_id` (`FK → skill.id`, nullable)를 추가해 `MS127↔S070`처럼 이름 기반이 아닌 명시적 FK로 연결. `employee_skill`은 `member_skill_id` (`FK → member_skill_catalog.id`) 참조로 변경.
> 3. **BE 리뷰 6건 전량 반영:**
>    - `profile_file.storage_path` 추가
>    - `decision_log.job_id` (`FK → processing_job.id`) 추가 (재시도 회차 추적) 및 `candidate_ids` 기본값 `'[]'`
>    - `project_client`, `project_domain`, `project_skill`에 `source_file_id`, `is_active`, `decision_id` 출처·활성 관리 보강
>    - `employee_job_skillset`에 `source_kind` (`PROFILE_JOB | MEMBER_JOB | MERGED`), `source_row_id`, `decision_id` 추가
>    - `participation_role.relation_type` (`DIRECT | COLLABORATION | MENTION | INFERRED`) 추가
> 4. **평가 누수 방지 주석 명시:** `skill.korean_names`에 가상 데이터 생성용 변형표 적재 금지 명시 (`vendor_skill_id`, `owner_client_id`와 함께 Seed 기본값 유지).

---

## 1. 인증 · 조직 (5개 테이블)

### 1-1. `users` — 서비스 로그인 계정 및 RBAC 권한
- 검토: `[ ] 유지` `[ ] 수정` `[ ] 삭제`

| 컬럼명 | 타입 | 제약 / 기본값 | 타입 선정 이유 & 용도 |
| --- | --- | --- | --- |
| `id` | `bigint` | PK, increment | 내부 계정 순차 PK (Spring Security / JWT subject) |
| `email` | `varchar(255)` | NOT NULL, UNIQUE | 로그인 ID. RFC 이메일 상한(254자)에 맞춘 `varchar(255)` |
| `password_hash` | `varchar(100)` | NOT NULL | BCrypt(60자) / Argon2 해시 문자열 저장용 여유 길이 |
| `name` | `varchar(100)` | NOT NULL | 사용자 표시 이름 |
| `role` | `varchar(20)` | NOT NULL, CHECK | 권한 Enum (`HR \| TEAM_LEAD \| PM` — `Role.java` 기준) |
| `employee_id` | `text` | NULL, UNIQUE, FK → `employee.id` | 사내 구성원 1:1 매핑 (팀장 권한 시 자기 팀 범위 판별). 외부/관리자 계정은 NULL 허용 |
| `is_active` | `boolean` | NOT NULL, default `true` | 계정 활성/비활성(퇴사·정지) |
| `created_at` | `timestamptz` | NOT NULL, default `now()` | 계정 생성 시각 |

### 1-2. `refresh_tokens` — JWT Refresh Token 관리
- 검토: `[ ] 유지` `[ ] 수정` `[ ] 삭제`

| 컬럼명 | 타입 | 제약 / 기본값 | 타입 선정 이유 & 용도 |
| --- | --- | --- | --- |
| `id` | `bigint` | PK, increment | 토큰 레코드 순차 PK |
| `user_id` | `bigint` | NOT NULL, FK → `users.id` | 소유 계정 |
| `token_hash` | `varchar(64)` | NOT NULL, UNIQUE | 원문 토큰 대신 SHA-256 해시(고정 64 hex)만 저장해 DB 유출 대비 |
| `expires_at` | `timestamptz` | NOT NULL | 만료 시각 |
| `revoked` | `boolean` | NOT NULL, default `false` | 로그아웃·강제 만료 여부 |
| `created_at` | `timestamptz` | NOT NULL, default `now()` | 발급 시각 |

### 1-3. `email_verifications` — 회원가입 이메일 인증 코드 (JEV-79/83/84)
- 검토: `[ ] 유지` `[ ] 수정` `[ ] 삭제`

| 컬럼명 | 타입 | 제약 / 기본값 | 타입 선정 이유 & 용도 |
| --- | --- | --- | --- |
| `email` | `varchar(255)` | PK | 이메일당 최신 인증 요청 1건 upsert 관리 |
| `code_hash` | `varchar(64)` | NOT NULL | 인증번호 SHA-256 해시(64자) |
| `expires_at` | `timestamptz` | NOT NULL | 인증코드 유효 만료 시각 |
| `attempts` | `int` | NOT NULL, default `0` | 오입력 시도 횟수 제한 카운터 |
| `verified_at` | `timestamptz` | NULL | 인증 완료 시각 (미완료 시 NULL) |
| `sent_at` | `timestamptz` | NOT NULL | 재발송 쿨다운 제어용 발송 시각 |

### 1-4. `team` — 표준 팀/조직 마스터 (🔴 Jev 판정 · JEV-87 → Neo4j `:Team`)
- 검토: `[ ] 유지` `[ ] 수정` `[ ] 삭제`

| 컬럼명 | 타입 | 제약 / 기본값 | 타입 선정 이유 & 용도 |
| --- | --- | --- | --- |
| `id` | `text` | PK | `standard.yml` 팀 표준 ID (`^T[0-9]{3,}$`, JEV-87 판정 대상) |
| `name` | `text` | NOT NULL | 표준 팀명 (`standard.yml team.team`). 개편 이력으로 동명 팀 가능성 고려해 `UNIQUE` 미적용 |
| `parent_team_id` | `text` | NULL, FK → `team.id` | 상위 조직 자기참조 (본부→팀 계층) |
| `leader_employee_id` | `text` | NULL, FK → `employee.id` | 현재 팀장 사번 |
| `from_year` | `smallint` | NULL | 조직 신설 연도 (`standard.yml team.from_year` 정수 그대로 적재) |
| `to_year` | `smallint` | NULL | 조직 종료 연도 (`null` = 현재 운영 중) |

### 1-5. `organization_membership` — 직원 발령·소속 이력
- 검토: `[ ] 유지` `[ ] 수정` `[ ] 삭제`

| 컬럼명 | 타입 | 제약 / 기본값 | 타입 선정 이유 & 용도 |
| --- | --- | --- | --- |
| `id` | `text` | PK | 소속 이력 식별자 (UUID 등 문자열) |
| `employee_id` | `text` | NOT NULL, FK → `employee.id` | 대상 직원 |
| `team_id` | `text` | NOT NULL, FK → `team.id` | Jev 정규화된 표준 팀 ID (JEV-87) |
| `role_in_org` | `varchar(50)` | NULL | 조직 내 직책/역할 (예: 팀장, 파트장, 팀원) |
| `start_date` | `date` | NOT NULL | 발령 시작일 (과거/현재/예정 소속 구분) |
| `end_date` | `date` | NULL | 발령 종료일 (재직/현 소속이면 NULL) |
| `is_current` | `boolean` | NOT NULL, default `false` | 현재 소속 여부 빠른 조회용 플래그 |
| `is_primary` | `boolean` | NOT NULL, default `true` | 겸직 시 주 소속 구분 |
| `decision_id` | `text` | NULL, FK → `decision_log.id` | 팀명 정규화 판정 근거 (JEV-87; 시드/수동 입력 시 NULL) |
| `source_file_id` | `text` | NULL, FK → `profile_file.id` | 출처 프로필 파일 (재업로드 대체 시 비활성화 범위 추적) |
| `is_active` | `boolean` | NOT NULL, default `true` | 이전 파일 단독 기원 사실 비활성화 플래그 |

---

## 2. 표준 엔티티 마스터 & 매핑 (16개 테이블)

> `standard.yml v3.0` (14개 섹션) 및 Neo4j 그래프 노드의 단일 기준(SSOT) 테이블입니다.
> - **🔴 Jev 정규화 판정 대상 (JEV-87 11종):** `client`, `project`, `role`, `skill`, `certification_master`, `team`, `domain`, `job`, `job_grade`, `skillset`, `member_skill_catalog`
> - **🟢 고정/사전 마스터:** `employee`, `tech_category`

### 2-1. `employee` — 직원 마스터 (🟢 Neo4j `:Employee`)
- 검토: `[ ] 유지` `[ ] 수정` `[ ] 삭제`

| 컬럼명 | 타입 | 제약 / 기본값 | 타입 선정 이유 & 용도 |
| --- | --- | --- | --- |
| `id` | `text` | PK | 구성원 사번/코드 (`P04` 등 문자열 체계) |
| `display_name` | `text` | NOT NULL | 이름/표시명 (합성데이터·실명 모두 길이 제한 없이 수용) |
| `current_team_id` | `text` | NULL, FK → `team.id` | 현재 소속 표시용 캐시. 팀장 권한은 현재 유효한 소속 이력으로 판정 |

### 2-2. `client` — 고객사 마스터 (🔴 Jev 판정 → Neo4j `:Client`)
- 검토: `[ ] 유지` `[ ] 수정` `[ ] 삭제`

| 컬럼명 | 타입 | 제약 / 기본값 | 타입 선정 이유 & 용도 |
| --- | --- | --- | --- |
| `id` | `text` | PK | `standard.yml` 고객사 ID (`^C[0-9]{2,}$`) |
| `name` | `text` | NOT NULL | 표준 고객사명 (`standard.yml client.client`) |
| `legal_name` | `text` | NULL | 정식 법인명 (예: 주식회사 OO) |
| `english_abbreviation` | `text` | NULL | 영문 약칭 (예: KB, SKT) |
| `group_name` | `text` | NULL | 계열 그룹명 (예: 신한금융그룹) |

### 2-3. `project` — 프로젝트 마스터 (🔴 Jev 판정 → Neo4j `:Project`)
- 검토: `[ ] 유지` `[ ] 수정` `[ ] 삭제`

| 컬럼명 | 타입 | 제약 / 기본값 | 타입 선정 이유 & 용도 |
| --- | --- | --- | --- |
| `id` | `text` | PK | `standard.yml` 프로젝트 ID (`^P[0-9]{4,}$`) |
| `name` | `text` | NOT NULL | 프로젝트명 (`standard.yml`에 동명 35건 존재 → `UNIQUE` 금지) |
| `program_key` | `text` | NULL | 1차·2차·고도화 등 동일 사업군 묶음 키 |
| `business_type` | `text` | NOT NULL, CHECK | 사업 유형 (`구축 \| 고도화 \| 운영`) — *검토: `varchar(20)` 통일 가능* |
| `stage` | `text` | NULL | 차수 표기 (`1차`, `2차`, `Phase 1` 등 자유 텍스트) |
| `project_year` | `int` | NOT NULL | 기준 연도 (정수 연도 집계·필터용) — *검토: `smallint` 통일 가능* |
| `contract_start_month` | `char(7)` | NOT NULL | `standard.yml project.start_date` (`YYYY-MM` 고정 7자, 로더 매핑) |
| `contract_end_month` | `char(7)` | NULL | `standard.yml project.end_date` (`YYYY-MM`, 진행 중이면 NULL, 로더 매핑) |
| `is_internal` | `boolean` | NOT NULL, default `false` | 사내 프로젝트 여부 |

### 2-4. `domain` — 산업/업무 도메인 마스터 (🔴 Jev 판정 · JEV-87 → Neo4j `:Domain`)
- 검토: `[ ] 유지` `[ ] 수정` `[ ] 삭제`

| 컬럼명 | 타입 | 제약 / 기본값 | 타입 선정 이유 & 용도 |
| --- | --- | --- | --- |
| `id` | `text` | PK | `standard.yml` 도메인 ID (`^D[0-9]{2,}$`, JEV-87 판정 대상) |
| `name` | `text` | NOT NULL, UNIQUE | 표준 도메인명 (`standard.yml domain.domain`) |

### 2-5. `role` — 프로젝트 수행 역할 마스터 (🔴 Jev 판정 → Neo4j `:Role`)
- 검토: `[ ] 유지` `[ ] 수정` `[ ] 삭제`

| 컬럼명 | 타입 | 제약 / 기본값 | 타입 선정 이유 & 용도 |
| --- | --- | --- | --- |
| `id` | `text` | PK | `standard.yml` 역할 ID (`^R[0-9]{2,}$`) |
| `name` | `text` | NOT NULL, UNIQUE | 표준 역할명 (`standard.yml role.role`, 예: PM, PL, AA, BA) |

### 2-6. `skill` — 표준 기술 마스터 (🔴 Jev 판정 → Neo4j `:Skill`)
- 검토: `[ ] 유지` `[ ] 수정` `[ ] 삭제`

| 컬럼명 | 타입 | 제약 / 기본값 | 타입 선정 이유 & 용도 |
| --- | --- | --- | --- |
| `id` | `text` | PK | `standard.yml` 기술 ID (`^S[0-9]{3,}$`) |
| `name` | `text` | NOT NULL | 표준 기술명 (`standard.yml skill.skill`, 530건) |
| `kind` | `text` | NOT NULL | 기술 성격 15종 (`standard.yml skill.kind`) — *검토: `varchar(40)` 가능* |
| `korean_names` | `jsonb` | NOT NULL, default `'[]'` | 운영 한글 별칭 (Seed 기본값 `'[]'`; **평가 누수 방지로 가상 데이터 변형표 적재 금지**, 출처 결정 필요) |
| `vendor_skill_id` | `text` | NULL, FK → `skill.id` | 상위 벤더/플랫폼 기술 자기참조 (Seed 시 NULL, 출처 결정 필요) |
| `owner_client_id` | `text` | NULL, FK → `client.id` | 고객사 전용 솔루션 소유 고객사 (Seed 시 NULL, 출처 결정 필요) |

### 2-7. `tech_category` — 보유기술 분류 마스터 (🟢 `standard.yml v3.0`)
- 검토: `[ ] 유지` `[ ] 수정` `[ ] 삭제`

| 컬럼명 | 타입 | 제약 / 기본값 | 타입 선정 이유 & 용도 |
| --- | --- | --- | --- |
| `id` | `text` | PK | `standard.yml` 분류 ID (`^TC[0-9]{2,}$`) |
| `category` | `text` | NOT NULL, UNIQUE | 보유기술 분류명 (`standard.yml tech_category.category`) |

### 2-8. `tech_category_skillset` — 보유기술 분류 ↔ 스킬셋 N:M 매핑
- 검토: `[ ] 유지` `[ ] 수정` `[ ] 삭제`

| 컬럼명 | 타입 | 제약 / 기본값 | 타입 선정 이유 & 용도 |
| --- | --- | --- | --- |
| `tech_category_id` | `text` | PK, FK → `tech_category.id` | 분류 ID (복합 PK) |
| `skillset_id` | `text` | PK, FK → `skillset.id` | 연결 스킬셋 ID (`standard.yml tech_category.skillsets`) |

### 2-9. `member_skill_catalog` — 보유기술·업무역량 마스터 (🔴 Jev 판정 · JEV-87 `MS001~MS162`)
- 검토: `[ ] 유지` `[ ] 수정` `[ ] 삭제`

| 컬럼명 | 타입 | 제약 / 기본값 | 타입 선정 이유 & 용도 |
| --- | --- | --- | --- |
| `id` | `text` | PK | 보유기술 표준 ID (`^MS[0-9]{3,}$`, `MS001~MS162` — Java/MySQL 등 동일 명칭도 분류별 독립 ID 부여) |
| `skill_name` | `text` | NOT NULL | `standard.yml member_skill.skill` (기술+업무역량 보유기술명) |
| `tech_category_id` | `text` | NOT NULL, FK → `tech_category.id` | 소속 보유기술 분류 ID |
| `skill_id` | `text` | NULL, FK → `skill.id` | 표준 `skill(S001~S530)` 명시적 연결 FK (예: `MS127 → S070`; 업무역량 전용 항목은 NULL) |
- **인덱스 제약:** `uq_member_skill_name_category`: `UNIQUE(skill_name, tech_category_id)`

### 2-10. `job` — 직무 마스터 (🔴 Jev 판정 · JEV-87 → Neo4j `:Job`)
- 검토: `[ ] 유지` `[ ] 수정` `[ ] 삭제`

| 컬럼명 | 타입 | 제약 / 기본값 | 타입 선정 이유 & 용도 |
| --- | --- | --- | --- |
| `id` | `text` | PK | `standard.yml` 직무 ID (`^J[0-9]{2,}$`, JEV-87 판정 대상) |
| `name` | `text` | NOT NULL, UNIQUE | 표준 직무명 (`standard.yml job.job`) |
| `job_definition` | `text` | NULL | 직무 표준 정의 장문 설명 |

### 2-11. `job_grade` — 직무 등급 마스터 (🔴 Jev 판정 · JEV-87 → Neo4j `:JobGrade`)
- 검토: `[ ] 유지` `[ ] 수정` `[ ] 삭제`

| 컬럼명 | 타입 | 제약 / 기본값 | 타입 선정 이유 & 용도 |
| --- | --- | --- | --- |
| `id` | `text` | PK | `standard.yml` 등급 ID (`^G[1-5]$`, JEV-87 판정 대상) |
| `name` | `text` | NOT NULL, UNIQUE | `Associate \| Pro \| Specialist \| Expert \| Master` |
| `sort_order` | `int` | NOT NULL | 서열 비교·정렬용 정수 (`G1→1` … `G5→5` 자동 파생) |

### 2-12. `skillset` — 스킬셋 마스터 (🔴 Jev 판정 · JEV-87 → Neo4j `:Skillset`)
- 검토: `[ ] 유지` `[ ] 수정` `[ ] 삭제`

| 컬럼명 | 타입 | 제약 / 기본값 | 타입 선정 이유 & 용도 |
| --- | --- | --- | --- |
| `id` | `text` | PK | `standard.yml` 스킬셋 ID (`^SS[0-9]{2,}$`, 2자리 `SS01~SS25` 허용) |
| `job_id` | `text` | NOT NULL, FK → `job.id` | 소속 직무 (3NF 단일 기준 — 직원 직무는 `skillset.job_id`로 파생) |
| `name` | `text` | NOT NULL | 표준 스킬셋명 (`standard.yml skillset.skillset`) |
| `skillset_scope` | `text` | NULL | 스킬셋 표준 역할 범위 설명 |

### 2-13. `certification_master` — 자격증 마스터 (🔴 Jev 판정 → Neo4j `:Certification`)
- 검토: `[ ] 유지` `[ ] 수정` `[ ] 삭제`

| 컬럼명 | 타입 | 제약 / 기본값 | 타입 선정 이유 & 용도 |
| --- | --- | --- | --- |
| `id` | `text` | PK | `standard.yml` 자격증 ID (`^CE[0-9]{3,}$`) |
| `name` | `text` | NOT NULL | 표준 자격증명 |
| `cert_type` | `text` | NOT NULL, CHECK | `국가인증 \| 국제인증 \| Vendor인증 \| 기타` — *검토: `varchar(20)` 가능* |
| `issuer` | `text` | NOT NULL | 발급기관명 (마스터 종속 — AI v3.0에서 단독 `CERT_ISSUER` 판정 없음) |

### 2-14. `project_client` — 프로젝트 ↔ 고객사 매핑 (Neo4j `:SERVES`)
- 검토: `[ ] 유지` `[ ] 수정` `[ ] 삭제`

| 컬럼명 | 타입 | 제약 / 기본값 | 타입 선정 이유 & 용도 |
| --- | --- | --- | --- |
| `project_id` | `text` | NOT NULL, FK → `project.id` | 프로젝트 ID |
| `client_id` | `text` | NOT NULL, FK → `client.id` | 고객사 ID |
| `relationship_kind` | `text` | NOT NULL, CHECK, default `'FINAL_CUSTOMER'` | `FINAL_CUSTOMER`(표준 Seed 기본) \| `CONTRACTING_PARTY`(프로필 행 계약 주체) |
| `decision_id` | `text` | 복합 FK의 일부 | SEED는 NULL, HR 근거는 해당 프로젝트·대상을 승인한 판정 필수 |
| `source_file_id` | `text` | NULL, FK → `profile_file.id` | 프로필 행 유래 출처 파일 (Seed 데이터는 NULL) |
| `is_active` | `boolean` | NOT NULL, default true | 공식 근거 철회 시에만 비활성화 |
| `id` | `bigint` | PK, 자동 발급 | 근거별 식별자 |
| `source` | `varchar(30)` | NOT NULL, CHECK | SEED 또는 HR_CONFIRMED |

### 2-15. `project_domain` — 프로젝트 ↔ 도메인 매핑 (Neo4j `:IN_DOMAIN`)
- 검토: `[ ] 유지` `[ ] 수정` `[ ] 삭제`

| 컬럼명 | 타입 | 제약 / 기본값 | 타입 선정 이유 & 용도 |
| --- | --- | --- | --- |
| `project_id` | `text` | NOT NULL, FK → `project.id` | 프로젝트 ID |
| `domain_id` | `text` | NOT NULL, FK → `domain.id` | 표준 도메인 ID |
| `decision_id` | `text` | 복합 FK의 일부 | SEED는 NULL, HR 근거는 해당 프로젝트·대상을 승인한 판정 필수 |
| `source_file_id` | `text` | NULL, FK → `profile_file.id` | 프로필 행 유래 출처 파일 (Seed 데이터는 NULL) |
| `is_active` | `boolean` | NOT NULL, default true | 공식 근거 철회 시에만 비활성화 |
| `id` | `bigint` | PK, 자동 발급 | 근거별 식별자 |
| `source` | `varchar(30)` | NOT NULL, CHECK | SEED 또는 HR_CONFIRMED |

### 2-16. `project_skill` — 프로젝트 ↔ 기술 매핑 (Neo4j `:USES_SKILL`)
- 검토: `[ ] 유지` `[ ] 수정` `[ ] 삭제`

| 컬럼명 | 타입 | 제약 / 기본값 | 타입 선정 이유 & 용도 |
| --- | --- | --- | --- |
| `project_id` | `text` | NOT NULL, FK → `project.id` | 프로젝트 ID |
| `skill_id` | `text` | NOT NULL, FK → `skill.id` | 표준 기술 ID |
| `evidence` | `jsonb` | NOT NULL | 어느 프로필/행에서 추출된 기술인지 근거 목록(JSON 배열/객체) |
| `decision_id` | `text` | 복합 FK의 일부 | SEED는 NULL, HR 근거는 해당 프로젝트·대상을 승인한 판정 필수 |
| `source_file_id` | `text` | NULL, FK → `profile_file.id` | 출처 프로필 파일 (근거 파일 보존) |
| `is_active` | `boolean` | NOT NULL, default true | 공식 근거 철회 시에만 비활성화 |
| `id` | `bigint` | PK, 자동 발급 | 근거별 식별자 |
| `source` | `varchar(30)` | NOT NULL, CHECK | SEED 또는 HR_CONFIRMED |

---

## 3. 경력 입력 · 정규화 · 묶음 검토(JEV-75) · 별칭 (6개 테이블)

### 3-1. `profile_file` — 업로드된 경력 프로필 파일/폼 버전 관리
- 검토: `[ ] 유지` `[ ] 수정` `[ ] 삭제`

| 컬럼명 | 타입 | 제약 / 기본값 | 타입 선정 이유 & 용도 |
| --- | --- | --- | --- |
| `id` | `text` | PK | 파일 식별자 (UUID 등) |
| `employee_id` | `text` | NOT NULL, FK → `employee.id` | 대상 직원 |
| `input_kind` | `varchar(20)` | NOT NULL, CHECK | 입력 경로 Enum (`MARKDOWN \| FORM`) |
| `file_name` | `text` | NULL | 원본 파일명 (폼 입력이면 NULL 가능) |
| `storage_path` | `text` | NULL | 원본 파일 저장 경로 / Object Storage Key (`FORM` 입력 시 NULL) |
| `sha256` | `varchar(64)` | NOT NULL | 중복 업로드 방지용 콘텐츠 SHA-256 해시(고정 64자) |
| `version` | `int` | NOT NULL | 직원별 업로드 순번 (1, 2, 3…) |
| `status` | `varchar(30)` | NOT NULL, CHECK | 처리 상태 (`QUEUED\|PROCESSING\|REVIEW_REQUIRED\|COMPLETED\|FAILED`) |
| `is_active` | `boolean` | NOT NULL, default `false` | 현재 유효 최신본 여부 |
| `uploaded_by` | `bigint` | NOT NULL, FK → `users.id` | 업로더 계정 ID |
| `uploaded_at` | `timestamptz` | NOT NULL, default `now()` | 업로드 시각 |
- **인덱스 제약 (3건):**
  - `uq_profile_file_employee_version`: `UNIQUE(employee_id, version)`
  - `uq_profile_file_active_employee`: `UNIQUE(employee_id) WHERE is_active = true` (동시 활성 방지)
  - `uq_profile_file_employee_sha256`: `UNIQUE(employee_id, sha256) WHERE status <> 'FAILED'` (동시 중복 업로드 `409` 경합 차단 + 실패 후 재업로드 허용)

### 3-2. `processing_job` — 비동기 파싱·정규화·Neo4j 동기화 잡
- 검토: `[ ] 유지` `[ ] 수정` `[ ] 삭제`

| 컬럼명 | 타입 | 제약 / 기본값 | 타입 선정 이유 & 용도 |
| --- | --- | --- | --- |
| `id` | `text` | PK | 잡 실행 식별자 |
| `file_id` | `text` | NOT NULL, FK → `profile_file.id` | 대상 프로필 파일 |
| `attempt` | `int` | NOT NULL | 재시도 회차 (1, 2, …) |
| `auto_retry_count` | `int` | NOT NULL, default `0` | 일시 장애 자동 재시도 횟수 (API-019·020 `autoRetryCount`) |
| `status` | `varchar(20)` | NOT NULL, CHECK | 잡 상태 (`QUEUED\|RUNNING\|SUCCEEDED\|FAILED`) |
| `graph_sync_status` | `varchar(20)` | NOT NULL, CHECK | Neo4j 투영 상태 (`NOT_REQUESTED\|PENDING\|RUNNING\|SYNCED\|FAILED\|SUPERSEDED`) |
| `catalog_version` | `text` | NOT NULL | BE가 잡 생성 시 기록하는 `standard.yml` 버전/해시 |
| `policy_version` | `text` | NOT NULL | 정규화·판정 정책 버전 (BE-AI API 계약 필드) |
| `model_version` | `text` | NULL | 실행 시점 Jev/LLM 모델 식별자 |
| `deadline_at` | `timestamptz` | NOT NULL | 접수 시점 + 15분 타임아웃 감시 기준 시각 |
| `graph_target_revision` | `int` | NOT NULL, default `1` | 목표 Neo4j 그래프 리비전 |
| `graph_applied_revision` | `int` | NULL | 실제 Neo4j 반영 완료 리비전 |
| `result_payload_sha256` | `varchar(64)` | NULL | 최초 수락한 AI callback canonical JSON SHA-256 (동일 재수신 `200 duplicate=true` / 내용 상이 `409` 판별) |
| `failure_stage` | `varchar(30)` | NULL, CHECK | 실패 단계 (`PARSE\|PREPROCESS\|JUDGE\|RETRY\|OUTPUT\|SAVE`) |
| `failure_code` | `text` | NULL | 실패 코드 |
| `failure_message` | `text` | NULL | 실패 상세 메시지 |
| `failure_retryable` | `boolean` | NULL | 자동/수동 재시도 가능 여부 (`AiFailureDetail.retryable`) |
| `usage_metrics` | `jsonb` | NULL | `AiUsageMetrics` 집계 (LLM 호출 수, input/output 토큰, 비용, 소요 ms) |
| `started_at` | `timestamptz` | NULL | 시작 시각 |
| `finished_at` | `timestamptz` | NULL | 종료 시각 |

### 3-3. `source_row` — 원본 마크다운/표 파싱 행 단위 스냅샷
- 검토: `[ ] 유지` `[ ] 수정` `[ ] 삭제`

| 컬럼명 | 타입 | 제약 / 기본값 | 타입 선정 이유 & 용도 |
| --- | --- | --- | --- |
| `id` | `text` | PK | 원본 행 식별자 |
| `file_id` | `text` | NOT NULL, FK → `profile_file.id` | 출처 파일 |
| `employee_id` | `text` | NOT NULL, FK → `employee.id` | 출처 직원 (파일 조인 없이 빠른 조회) |
| `line` | `int` | NOT NULL | 마크다운 원본 줄 번호 (근거 위치 추적) |
| `section` | `text` | NOT NULL | 섹션명 (예: `project`, `certification`, `assignment`) |
| `subsection` | `text` | NULL | 하위 섹션명 |
| `cells` | `jsonb` | NOT NULL | 섹션마다 열 개수가 다르므로 원문 셀 dict/배열 그대로 보관 |
- **인덱스 제약:** `uq_source_row_file_line`: `UNIQUE(file_id, line)`

### 3-4. `review_cluster` — HR 묶음 검토 큐 (JEV-75)
- 검토: `[ ] 유지` `[ ] 수정` `[ ] 삭제`

| 컬럼명 | 타입 | 제약 / 기본값 | 타입 선정 이유 & 용도 |
| --- | --- | --- | --- |
| `id` | `text` | PK | 검토 묶음 식별자 |
| `entity_type` | `varchar(30)` | NOT NULL, CHECK | JEV-87 판정 대상 11종 (`CLIENT\|PROJECT\|ROLE\|SKILL\|CERTIFICATION\|TEAM\|DOMAIN\|JOB\|JOB_GRADE\|SKILLSET\|MEMBER_SKILL`) |
| `cluster_key` | `text` | NOT NULL | 정규화 전 묶음 키 (프로젝트는 고객사 문맥 결합 문자열) |
| `representative_text` | `text` | NOT NULL | HR 화면에 노출할 대표 원문 표기 |
| `mention_count` | `int` | NOT NULL | 전체 등장 횟수 |
| `employee_count` | `int` | NOT NULL | 영향 받는 직원 수 |
| `status` | `varchar(20)` | NOT NULL, CHECK | 검토 상태 (`PENDING \| CONFIRMED \| EXCLUDED`) |
| `resolved_standard_id` | `text` | NULL | HR이 확정한 표준 마스터 ID (다형적 참조 — **서비스 레이어 실존 검증 필수**) |
| `resolved_by` | `bigint` | NULL, FK → `users.id` | 검토 완료한 HR 계정 |
| `resolved_at` | `timestamptz` | NULL | 확정 시각 |
| `version` | `int` | NOT NULL, default `1` | 동시 HR 검토 충돌 방지용 Optimistic Lock 버전 |
- **인덱스 제약:** `uq_review_cluster_type_key`: `UNIQUE(entity_type, cluster_key)`

### 3-5. `decision_log` — 정규화·HR 검토 이력 (Append-Only 감사 원장)
- 검토: `[ ] 유지` `[ ] 수정` `[ ] 삭제`

| 컬럼명 | 타입 | 제약 / 기본값 | 타입 선정 이유 & 용도 |
| --- | --- | --- | --- |
| `id` | `text` | PK | 판정 이력 식별자 |
| `job_id` | `text` | NULL, FK → `processing_job.id` | 판정을 생성한 잡 실행 ID — 재시도 회차(`attempt`) 추적 (HR 수동 판정은 NULL 가능) |
| `source_row_id` | `text` | NOT NULL, FK → `source_row.id` | 원문 행 참조 |
| `review_cluster_id` | `text` | NULL, FK → `review_cluster.id` | HR 묶음 검토를 거친 경우 클러스터 참조 |
| `mention_id` | `text` | NOT NULL | AI 콜백 `mentionId` (`{canonicalSourceRowId}:{source_field}:{fragment_index}`) 1:1 대응 |
| `source_field` | `text` | NOT NULL | 행 내 추출 필드명 (예: `project_name`, `skills`) |
| `fragment_index` | `int` | NULL | 콤마 분리된 다중 토큰 중 순번 (단일 값이면 NULL) |
| `raw_text` | `text` | NOT NULL | 원문 표기(raw) 보존 — HR 검토 화면 및 별칭 승격용 |
| `entity_type` | `varchar(30)` | NOT NULL | JEV-87 판정 대상 11종 |
| `standard_id` | `text` | NULL | 매핑된 표준 ID (다형적 참조 — **서비스 레이어 실존 검증 필수**) |
| `status` | `varchar(30)` | NOT NULL, CHECK | `AUTO_CONFIRMED\|REVIEW_REQUIRED\|HR_CONFIRMED\|EXCLUDED` |
| `hr_reason` | `varchar(30)` | NULL, CHECK | `REVIEW_REQUIRED` 세부 사유 코드 (`NEW\|UNDECIDABLE\|LOW_CONFIDENCE\|ERROR`) |
| `method` | `varchar(30)` | NOT NULL, CHECK | 판정 수단 (`ALIAS\|RULE\|JEV\|JEV_RETRY\|ERROR\|HR`) |
| `confidence` | `numeric(5,4)` | NULL | 모델 신뢰도 `0.0000` ~ `1.0000` (정확한 소수 4자리) |
| `initial_model_decision` | `text` | NULL | HR 수정 전 최초 모델 판정값 보존 |
| `model_version` | `text` | NULL | 판정에 사용된 모델 버전 (AI 결과에 추가 예정) |
| `candidate_ids` | `jsonb` | NOT NULL, default `'[]'` | 검색 상위 후보·모델 제안(`suggestions`) 배열 (HR 검토 UI 선택지용) |
| `evidence_sentence` | `text` | NULL | NFR-01 판정 근거 문장 (AI 채움 정의 합의 필요) |
| `reason` | `text` | NULL | 판정/수정 사유 설명 (AI DTO nullable 반영) |
| `actor_user_id` | `bigint` | NULL, FK → `users.id` | HR 수동 판정 시 작업자 (자동 판정은 NULL) |
| `previous_decision_id` | `text` | NULL, FK → `decision_log.id` | 수정/되돌리기 시 직전 판정 자기참조 체인 |
| `is_latest` | `boolean` | NOT NULL, default `true` | 최신 유효 판정 플래그 |
| `created_at` | `timestamptz` | NOT NULL, default `now()` | 판정 기록 시각 |
| `approved_project_id` | `text` | NULL, FK → project.id | HR이 공식 관계를 승인한 프로젝트 |
| `approved_client_kind` | `text` | NULL, 조건부 필수 | HR이 확인한 최종 고객 또는 계약 주체 |
- **인덱스 제약:** `uq_decision_log_latest`: `UNIQUE (source_row_id, source_field, COALESCE(fragment_index, -1)) WHERE is_latest = true`

### 3-6. `entity_alias` — 정규화 학습 별칭 사전
- 검토: `[ ] 유지` `[ ] 수정` `[ ] 삭제`

| 컬럼명 | 타입 | 제약 / 기본값 | 타입 선정 이유 & 용도 |
| --- | --- | --- | --- |
| `id` | `text` | PK | 별칭 식별자 |
| `entity_type` | `varchar(30)` | NOT NULL | JEV-87 판정 대상 11종 |
| `standard_id` | `text` | NOT NULL | 매핑 대상 표준 마스터 ID (다형적 참조 — **서비스 레이어 실존 검증 필수**) |
| `alias_text` | `text` | NOT NULL | 원문 별칭 문자열 |
| `lookup_key` | `text` | NOT NULL | 공백/대소문자 정규화된 빠른 조회 키 |
| `context_key` | `text` | NOT NULL, default `''` | 동명이인/동명 프로젝트 구분 문맥 키 (없으면 빈 문자열로 UNIQUE 결합 가능) |
| `source` | `varchar(30)` | NOT NULL, CHECK | 출처 (`SEED \| HR_CONFIRMED`) |
| `confidence` | `numeric(5,4)` | NULL | 정규화 판정의 참고 신뢰도 (`0.0000`~`1.0000`) |
| `decision_id` | `text` | NULL, FK → `decision_log.id` | 동일 유형·표준 ID의 HR 승인 판정 (`source = 'SEED'` 적재 시 NULL 허용) |
| `cluster_id` | `text` | NULL, FK → `review_cluster.id` | HR 묶음 검토에서 승격된 경우 참조 |
| `is_active` | `boolean` | NOT NULL, default `true` | 현재 사용 중인 별칭 여부 |
| `deactivated_at` | `timestamptz` | NULL | 비활성화(철회) 시각 |
| `created_at` | `timestamptz` | NOT NULL, default `now()` | 등록 시각 (별칭 목록 정렬) |
- **인덱스 제약:** `uq_entity_alias_active`: `UNIQUE (entity_type, lookup_key, context_key) WHERE is_active = true`

---

## 4. 직원 수행이력 & 🟡 전처리 상세 (11개 테이블)

> 챗봇 응답 모달 및 상세 프로필 화면에 근거로 표시되는 RDB 핵심 도메인입니다.
> 재업로드 시 이전 파일 단독 기원 사실을 비활성화하기 위해 파일 스코프(`source_file_id`, `is_active`)를 포함합니다.

### 4-1. `profile_career` — 직원 총 경력·근속 연차 (1:1)
- 검토: `[ ] 유지` `[ ] 수정` `[ ] 삭제`

| 컬럼명 | 타입 | 제약 / 기본값 | 타입 선정 이유 & 용도 |
| --- | --- | --- | --- |
| `employee_id` | `text` | PK, FK → `employee.id` | 직원당 1행 1:1 식별 관계 |
| `total_years` | `numeric(4,1)` | NULL | 전체 경력 연수 (예: `12.5`년 — 소수 1자리 정확 표현, 최대 999.9) |
| `tenure_years` | `numeric(4,1)` | NULL | 당사 근속 연수 (팀장 C 경력 정체 X축 활용) |
| `source_row_id` | `text` | NULL, FK → `source_row.id` | 추출 원문 행 |
| `source_file_id` | `text` | NULL, FK → `profile_file.id` | 최신 반영 출처 프로필 파일 |

### 4-2. `employee_job_skillset` — 직원별 등급·스킬셋 레벨 (`profile_job` + `member_job` 통합)
- 검토: `[ ] 유지` `[ ] 수정` `[ ] 삭제`

| 컬럼명 | 타입 | 제약 / 기본값 | 타입 선정 이유 & 용도 |
| --- | --- | --- | --- |
| `id` | `text` | PK | 레코드 식별자 |
| `employee_id` | `text` | NOT NULL, FK → `employee.id` | 대상 직원 |
| `job_grade_id` | `text` | NOT NULL, FK → `job_grade.id` | 표준 직무등급 ID (🔴 Jev 판정 · JEV-87 → Neo4j) |
| `skillset_id` | `text` | NOT NULL, FK → `skillset.id` | 표준 스킬셋 ID (🔴 Jev 판정 · JEV-87 → Neo4j; 소속 직무 `job_id`는 `skillset.job_id`로 3NF 정규화) |
| `source_kind` | `varchar(20)` | NOT NULL, CHECK, default `'MERGED'` | 전처리 원본 표 출처 구분 (`PROFILE_JOB \| MEMBER_JOB \| MERGED`) |
| `level` | `int` | NOT NULL | 스킬셋 레벨 `1~5` (현재 프로필 조회) |
| `career_months` | `int` | NULL | 해당 직무 경력 개월 수 (정수 월 합산에 유리) |
| `granted_date` | `date` | NULL | 스킬셋 부여일 (`profile_job`) |
| `description` | `text` | NULL | 직무/스킬셋 상세 설명 (`member_job`, 챗봇 모달) |
| `level_reason` | `text` | NULL | 레벨 산정 사유 (`member_job`, 챗봇 모달) |
| `evidence` | `jsonb` | NOT NULL | 병합 시 두 원본 행과 필드별 판정 ID 보존 |
| `source_row_id` | `text` | NULL, FK → `source_row.id` | 원문 행 추적 |
| `decision_id` | `text` | NULL, FK → `decision_log.id` | 스킬셋/직무 정규화 판정 근거 (JEV-87) |
| `source_file_id` | `text` | NULL, FK → `profile_file.id` | 출처 프로필 파일 (재업로드 대체 시 비활성화 범위) |
| `is_active` | `boolean` | NOT NULL, default `true` | 유효 여부 |

### 4-3. `employee_assignment_item` — 소속 기간별 주요 수행업무
- 검토: `[ ] 유지` `[ ] 수정` `[ ] 삭제`

| 컬럼명 | 타입 | 제약 / 기본값 | 타입 선정 이유 & 용도 |
| --- | --- | --- | --- |
| `id` | `text` | PK | 항목 식별자 |
| `membership_id` | `text` | NOT NULL, FK → `organization_membership.id` | 소속 발령 이력 참조 |
| `assignment_item` | `text` | NOT NULL | 수행업무·역할 문장 (챗봇 모달 표시; `source`/`source_note`/`item_name`은 v3.0 제외) |
| `source_row_id` | `text` | NULL, FK → `source_row.id` | 원문 행 추적 |
| `source_file_id` | `text` | NULL, FK → `profile_file.id` | 출처 프로필 파일 |
| `is_active` | `boolean` | NOT NULL, default `true` | 유효 여부 |

### 4-4. `participation` — 직원 ↔ 프로젝트 수행 이력 (Neo4j `:PARTICIPATED_IN`)
- 검토: `[ ] 유지` `[ ] 수정` `[ ] 삭제`

| 컬럼명 | 타입 | 제약 / 기본값 | 타입 선정 이유 & 용도 |
| --- | --- | --- | --- |
| `id` | `text` | PK | 수행 이력 식별자 (동일 프로젝트 재투입 가능하므로 대리 PK 사용) |
| `employee_id` | `text` | NOT NULL, FK → `employee.id` | 수행 직원 |
| `project_id` | `text` | NOT NULL, FK → `project.id` | 정규화 프로젝트 ID |
| `start_date` | `date` | NULL | 프로젝트 투입 시작일 (투입 가능·기간 겹침 판별 기준) |
| `end_date` | `date` | NULL | 프로젝트 투입 종료일 (`end_date` 잔여기간 최소 산출 기준) |
| `start_month` | `char(7)` | NULL | 월 단위 원문(`YYYY-MM`) 보존용 |
| `end_month` | `char(7)` | NULL | 월 단위 원문(`YYYY-MM`) 보존용 |
| `is_ongoing` | `boolean` | NOT NULL, default `false` | 현재 진행 중 여부 |
| `relation_type` | `varchar(20)` | NOT NULL, CHECK | 수행 근거 강도 (`DIRECT\|COLLABORATION\|MENTION\|INFERRED`) |
| `achievement` | `text` | NULL | 주요 성과 자유 서술 (챗봇 모달 근거) |
| `source_row_id` | `text` | NOT NULL, FK → `source_row.id` | 원문 행 |
| `decision_id` | `text` | NOT NULL, FK → `decision_log.id` | 프로젝트 정규화 판정 |
| `source_file_id` | `text` | NULL, FK → `profile_file.id` | 출처 프로필 파일 (하위 `participation_role`/`participation_skill`이 활성 범위 상속 — 조회 시 `p.is_active = true` 필수) |
| `is_active` | `boolean` | NOT NULL, default `true` | 유효 여부 |

### 4-5. `participation_role` — 프로젝트 수행 시 맡은 역할 (`detail` 제외)
- 검토: `[ ] 유지` `[ ] 수정` `[ ] 삭제`

| 컬럼명 | 타입 | 제약 / 기본값 | 타입 선정 이유 & 용도 |
| --- | --- | --- | --- |
| `id` | `text` | PK | 레코드 식별자 (파일 출처·활성 여부는 `participation.is_active` 상속) |
| `participation_id` | `text` | NOT NULL, FK → `participation.id` | 소속 프로젝트 수행 이력 |
| `role_id` | `text` | NOT NULL, FK → `role.id` | 정규화 역할 ID |
| `relation_type` | `varchar(20)` | NOT NULL, CHECK, default `'DIRECT'` | 역할 근거 강도 (`DIRECT\|COLLABORATION\|MENTION\|INFERRED`) |
| `decision_id` | `text` | NULL, FK → `decision_log.id` | 역할 정규화 판정 |
- **인덱스 제약:** `uq_participation_role`: `UNIQUE(participation_id, role_id)`

### 4-6. `participation_skill` — 프로젝트에서 실제 적용한 기술 (Neo4j `:APPLIED_SKILL`, `version` 제외)
- 검토: `[ ] 유지` `[ ] 수정` `[ ] 삭제`

| 컬럼명 | 타입 | 제약 / 기본값 | 타입 선정 이유 & 용도 |
| --- | --- | --- | --- |
| `id` | `text` | PK | 레코드 식별자 (파일 출처·활성 여부는 `participation.is_active` 상속) |
| `participation_id` | `text` | NOT NULL, FK → `participation.id` | 소속 프로젝트 수행 이력 |
| `skill_id` | `text` | NOT NULL, FK → `skill.id` | 정규화 기술 ID (`S001~S530`) |
| `relation_type` | `varchar(20)` | NOT NULL, CHECK | 적용 관계 구분 (`DIRECT\|COLLABORATION\|MENTION\|INFERRED`) |
| `evidence_text` | `text` | NULL | 챗봇 모달에 노출할 근거 문장 발췌 |
| `confidence` | `numeric(5,4)` | NULL | 추출 신뢰도 (`0.0000`~`1.0000`) |
| `decision_id` | `text` | NULL, FK → `decision_log.id` | 기술 정규화 판정 |
- **인덱스 제약:** `uq_participation_skill`: `UNIQUE(participation_id, skill_id)`

### 4-7. `employee_skill` — 직원 보유기술 및 숙련도 (Neo4j `:HAS_SKILL`)
- 검토: `[ ] 유지` `[ ] 수정` `[ ] 삭제`

| 컬럼명 | 타입 | 제약 / 기본값 | 타입 선정 이유 & 용도 |
| --- | --- | --- | --- |
| `employee_id` | `text` | PK, FK → `employee.id` | 직원 ID (복합 PK, 직원·기술별 최신값 유지) |
| `member_skill_id` | `text` | PK, FK → `member_skill_catalog.id` | 🔴 Jev 판정 MS ID (`MS001~MS162`) 참조 |
| `proficiency` | `varchar(20)` | NULL, CHECK | 숙련도 Enum (`HIGH \| MEDIUM \| LOW`) |
| `evidence` | `jsonb` | NOT NULL | 보유 근거 메타데이터 |
| `decision_id` | `text` | NULL, FK → `decision_log.id` | 보유기술 정규화 판정 근거 (JEV-87) |
| `source_file_id` | `text` | NULL, FK → `profile_file.id` | 출처 프로필 파일 |
| `is_active` | `boolean` | NOT NULL, default `true` | 유효 여부 |

### 4-8. `core_competency` — 핵심역량 문장 (RDB 전용, 모달 표시)
- 검토: `[ ] 유지` `[ ] 수정` `[ ] 삭제`

| 컬럼명 | 타입 | 제약 / 기본값 | 타입 선정 이유 & 용도 |
| --- | --- | --- | --- |
| `id` | `text` | PK | 식별자 |
| `employee_id` | `text` | NOT NULL, FK → `employee.id` | 대상 직원 |
| `sentence` | `text` | NOT NULL | 핵심역량 서술 문장 |
| `source_row_id` | `text` | NULL, FK → `source_row.id` | 원문 행 |
| `source_file_id` | `text` | NULL, FK → `profile_file.id` | 출처 프로필 파일 |
| `is_active` | `boolean` | NOT NULL, default `true` | 유효 여부 |

### 4-9. `employee_certification` — 직원 보유 자격증 (Neo4j `:HAS_CERTIFICATION`)
- 검토: `[ ] 유지` `[ ] 수정` `[ ] 삭제`

| 컬럼명 | 타입 | 제약 / 기본값 | 타입 선정 이유 & 용도 |
| --- | --- | --- | --- |
| `id` | `text` | PK | 식별자 (동일 자격 갱신 취득 가능성 고려해 대리 PK) |
| `employee_id` | `text` | NOT NULL, FK → `employee.id` | 대상 직원 |
| `certification_id` | `text` | NOT NULL, FK → `certification_master.id` | 표준 자격증 ID |
| `acquired_date` | `date` | NULL | 취득일 (챗봇 모달 표시) |
| `decision_id` | `text` | NULL, FK → `decision_log.id` | 자격증명 정규화 판정 |
| `source_file_id` | `text` | NULL, FK → `profile_file.id` | 출처 프로필 파일 |
| `is_active` | `boolean` | NOT NULL, default `true` | 유효 여부 |
- **인덱스 제약:** `uq_employee_certification`: `UNIQUE NULLS NOT DISTINCT (employee_id, certification_id, acquired_date)` (PostgreSQL 15+)

### 4-10. `expert_activity` — 사내외 강의·기술자문 활동 (RDB 전용, 모달 표시)
- 검토: `[ ] 유지` `[ ] 수정` `[ ] 삭제`

| 컬럼명 | 타입 | 제약 / 기본값 | 타입 선정 이유 & 용도 |
| --- | --- | --- | --- |
| `id` | `text` | PK | 식별자 |
| `employee_id` | `text` | NOT NULL, FK → `employee.id` | 대상 직원 |
| `title` | `text` | NOT NULL | 활동/강의 제목 |
| `scope` | `varchar(20)` | NULL, CHECK | 구분 (`사내 \| 대외`) |
| `activity_type` | `varchar(30)` | NULL, CHECK | 유형 (`강의 \| 기술자문 \| 기타`) |
| `start_date` | `date` | NULL | 시작일 |
| `end_date` | `date` | NULL | 종료일 |
| `description` | `text` | NULL | 상세 내용 |
| `source_row_id` | `text` | NULL, FK → `source_row.id` | 원문 행 |
| `source_file_id` | `text` | NULL, FK → `profile_file.id` | 출처 프로필 파일 |
| `is_active` | `boolean` | NOT NULL, default `true` | 유효 여부 |

### 4-11. `award` — 수상 이력 (RDB 전용, 모달 표시)
- 검토: `[ ] 유지` `[ ] 수정` `[ ] 삭제`

| 컬럼명 | 타입 | 제약 / 기본값 | 타입 선정 이유 & 용도 |
| --- | --- | --- | --- |
| `id` | `text` | PK | 식별자 |
| `employee_id` | `text` | NOT NULL, FK → `employee.id` | 대상 직원 |
| `title` | `text` | NOT NULL | 상명 |
| `award_date` | `date` | NULL | 수상일 |
| `awarded_by` | `text` | NULL | 수여기관 |
| `reason` | `text` | NULL | 수상 사유 |
| `source_row_id` | `text` | NULL, FK → `source_row.id` | 원문 행 |
| `source_file_id` | `text` | NULL, FK → `profile_file.id` | 출처 프로필 파일 |
| `is_active` | `boolean` | NOT NULL, default `true` | 유효 여부 |

---

## 5. 운영 · 배정 가용성 · 인력 수요 · 기술 전환 (5개 테이블 — 배치 확정은 후속 개발)

### 5-1. `project_assignment` — 프로젝트 시작/종료일 기준 배치 확정
- 검토: `[ ] 유지` `[ ] 수정` `[ ] 삭제`
- **후속 개발.** PoC 가용성은 개인 참여 일정에서 조회한다. 배치 확정 저장은 후속 범위다.

| 컬럼명 | 타입 | 제약 / 기본값 | 타입 선정 이유 & 용도 |
| --- | --- | --- | --- |
| `id` | `text` | PK | 배정 식별자 |
| `employee_id` | `text` | NOT NULL, FK → `employee.id` | 대상 직원 |
| `project_id` | `text` | NOT NULL, FK → `project.id` | 대상 프로젝트 |
| `requirement_id` | `text` | NULL, FK → `staffing_requirement.id` | 연계 인력 수요 (PM 배치 확정 시 추적) |
| `role_id` | `text` | NULL, FK → `role.id` | 배정 역할 |
| `start_date` | `date` | NOT NULL | 프로젝트 투입 시작일 |
| `end_date` | `date` | NULL | 프로젝트 투입 종료일 |
| `assignment_status` | `varchar(20)` | NOT NULL, CHECK | 배치 결정 상태 (`PROPOSED \| CONFIRMED \| CANCELLED`; PoC 가용성은 participation 기준) |
| `mobility_constraint` | `varchar(30)` | NULL | 이동 제약 사유 코드 (FR-06.05) |
| `decided_by` | `bigint` | NULL, FK → `users.id` | 배치 확정자 계정 |
| `decided_at` | `timestamptz` | NULL | 배치 확정 시각 |
| `updated_at` | `timestamptz` | NOT NULL, default `now()` | 최종 갱신 시각 |

### 5-2. `staffing_requirement` — 프로젝트 인력 수요 등록 (HR-B, PM-A)
- 검토: `[ ] 유지` `[ ] 수정` `[ ] 삭제`

| 컬럼명 | 타입 | 제약 / 기본값 | 타입 선정 이유 & 용도 |
| --- | --- | --- | --- |
| `id` | `text` | PK | 수요 식별자 |
| `project_id` | `text` | NULL, FK → `project.id` | 연계 프로젝트 (신규 수주 전이면 NULL) |
| `title` | `text` | NOT NULL | 수요 공고/요청명 |
| `role_id` | `text` | NULL, FK → `role.id` | 필요 역할 |
| `required_headcount` | `int` | NOT NULL | 필요 인원수 |
| `start_date` | `date` | NOT NULL | 투입 시작 희망일 |
| `end_date` | `date` | NULL | 투입 종료 예정일 |
| `status` | `varchar(20)` | NOT NULL, CHECK | 진행 상태 (`OPEN \| FILLED \| CLOSED`) |
| `created_by` | `bigint` | NOT NULL, FK → `users.id` | 등록자 계정 |

### 5-3. `staffing_requirement_skill` — 인력 수요별 필수/우대 기술
- 검토: `[ ] 유지` `[ ] 수정` `[ ] 삭제`

| 컬럼명 | 타입 | 제약 / 기본값 | 타입 선정 이유 & 용도 |
| --- | --- | --- | --- |
| `requirement_id` | `text` | PK, FK → `staffing_requirement.id` | 수요 ID (복합 PK) |
| `skill_id` | `text` | PK, FK → `skill.id` | 요구 기술 ID (복합 PK) |
| `requirement_level` | `varchar(20)` | NOT NULL, CHECK | 필수/우대 구분 (`MUST \| PREFERRED`) |
| `min_experience_months` | `int` | NULL | 최소 요구 경력 개월 수 |

### 5-4. `skill_relation` — 기술 유사/인접/선행 관계 (Neo4j `:SIMILAR_TO`)
- 검토: `[ ] 유지` `[ ] 수정` `[ ] 삭제`

| 컬럼명 | 타입 | 제약 / 기본값 | 타입 선정 이유 & 용도 |
| --- | --- | --- | --- |
| `from_skill_id` | `text` | PK, FK → `skill.id` | 기준 기술 (복합 PK) |
| `to_skill_id` | `text` | PK, FK → `skill.id` | 연관 기술 (복합 PK) |
| `relation_type` | `varchar(20)` | NOT NULL, CHECK | 관계 유형 (`SIMILAR \| ADJACENT \| PREREQUISITE`) |
| `weight` | `numeric(4,3)` | NOT NULL | 유사/전환 가중치 `0.000` ~ `1.000` (정확한 소수 3자리) |
| `evidence` | `text` | NULL | 관계 설정 근거 |

### 5-5. `skill_transition_case` — 사내 기술 전환 선례 (HR-B)
- 검토: `[ ] 유지` `[ ] 수정` `[ ] 삭제`

| 컬럼명 | 타입 | 제약 / 기본값 | 타입 선정 이유 & 용도 |
| --- | --- | --- | --- |
| `id` | `text` | PK | 선례 식별자 |
| `from_skill_id` | `text` | NOT NULL, FK → `skill.id` | 기존 보유 기술 |
| `to_skill_id` | `text` | NOT NULL, FK → `skill.id` | 전환 성공 기술 |
| `employee_id` | `text` | NULL, FK → `employee.id` | 익명/집계 선례일 수 있어 NULL 허용 |
| `transition_months` | `int` | NULL | 전환 소요 개월 수 |
| `source_evidence` | `text` | NULL | 선례 출처·근거 설명 |
| `verified` | `boolean` | NOT NULL, default `false` | HR 검증 완료 여부 |
