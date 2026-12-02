# JevRA v3.4 PoC ERD 테이블 한국어 설명서

- **기준 스키마**: [`jevra-erd-v3.dbml`](./jevra-erd-v3.dbml) (2026-11-25, PostgreSQL 16 · 총 **38개 테이블** · **82개 FK**)
- **제외된 후속 개발 테이블 (5개)**: `project_assignment`, `staffing_requirement`, `staffing_requirement_skill`, `skill_relation`, `skill_transition_case`

---

## 한눈에 보는 전체 테이블 목록 (38개)

### 1. 인증 · 조직 (5개)

| # | 테이블명 | 한국어 이름 | 한 줄 역할 | 비고 |
| :-: | :--- | :--- | :--- | :--- |
| 1 | `users` | 사용자 계정 | 로그인 계정·권한(HR / 팀장 / PM) 및 사내 구성원 연결 | BE 구현 완료 |
| 2 | `refresh_tokens` | 리프레시 토큰 | JWT 재발급·토큰 회전·로그아웃 폐기 관리 | BE 구현 완료 |
| 3 | `email_verifications` | 이메일 인증 코드 | 회원가입 시 6자리 인증번호 발급·검증 기록 | BE 구현 완료 |
| 4 | `team` | 팀(조직) 마스터 | 사내 팀 목록, 상위 팀 계층, 현재 팀장 정보 | 🔴 AI 판정 · Neo4j `:Team` |
| 5 | `organization_membership` | 발령·소속 이력 | 직원이 어느 팀에 언제 소속되었는지 이력(팀장 권한 판별 기준) | 🟡 기간 전처리 |

### 2. 표준 엔티티 마스터 & 프로젝트 공식 관계 (16개)

| # | 테이블명 | 한국어 이름 | 한 줄 역할 | 비고 |
| :-: | :--- | :--- | :--- | :--- |
| 6 | `employee` | 사내 구성원(직원) | 직원 기본 식별 정보(ID, 이름, 현재 팀 캐시) | 🟢 사전 · Neo4j `:Employee` |
| 7 | `client` | 고객사 마스터 | 공식 고객사·그룹사 표준 목록 (`C01~`) | 🔴 AI 판정 · Neo4j `:Client` |
| 8 | `project` | 프로젝트 마스터 | 공식 프로젝트 목록(사업유형·차수·계약 기간, `P0001~`) | 🔴 AI 판정 · Neo4j `:Project` |
| 9 | `domain` | 산업 도메인 마스터 | 금융·제조·통신 등 산업군 표준 목록 (`D01~`) | 🔴 AI 판정 · Neo4j `:Domain` |
| 10 | `role` | 프로젝트 역할 마스터 | PM, PL, 백엔드 개발 등 프로젝트 수행 역할 (`R01~`) | 🔴 AI 판정 · Neo4j `:Role` |
| 11 | `skill` | 표준 기술 마스터 | 프로젝트 수행 기술 표준 사전 (`S001~`) | 🔴 AI 판정 · Neo4j `:Skill` |
| 12 | `tech_category` | 보유기술 분류 마스터 | 보유기술 대분류 목록 (`TC01~TC55`) | 🟢 사전 마스터 |
| 13 | `tech_category_skillset` | 보유기술 분류-스킬셋 매핑 | 보유기술 분류와 스킬셋 간의 다대다 연결표 | 🟢 사전 매핑 |
| 14 | `member_skill_catalog` | 구성원 보유기술 카탈로그 | 개인 프로필 보유기술+업무역량 표준 목록 (`MS001~MS162`) | 🔴 AI 판정 · `skill` 연결 |
| 15 | `job` | 직무 마스터 | 개발, 아키텍트, 컨설팅 등 직무 표준 목록 (`J01~`) | 🔴 AI 판정 · Neo4j `:Job` |
| 16 | `job_grade` | 직무등급 마스터 | Associate~Master 5단계 등급 (`G1~G5`) | 🔴 AI 판정 · Neo4j `:JobGrade` |
| 17 | `skillset` | 스킬셋 마스터 | 직무 하위 전문 분야(스킬셋) 목록 (`SS01~`) | 🔴 AI 판정 · Neo4j `:Skillset` |
| 18 | `certification_master` | 자격증 마스터 | 자격증명·유형·발급기관 표준 사전 (`CE001~`) | 🔴 AI 판정 · Neo4j `:Certification` |
| 19 | `project_client` | 프로젝트-고객사 공식 관계 | 프로젝트의 최종 고객사 / 계약 주체 근거 목록 | Neo4j `:SERVES` |
| 20 | `project_domain` | 프로젝트-도메인 공식 관계 | 프로젝트가 속한 산업 도메인 근거 목록 | Neo4j `:IN_DOMAIN` |
| 21 | `project_skill` | 프로젝트-기술 공식 관계 | 프로젝트에서 공식적으로 사용한 기술 근거 목록 | Neo4j `:USES_SKILL` |

### 3. 경력 입력 · AI 정규화 · HR 묶음 검토 · 별칭 (6개)

| # | 테이블명 | 한국어 이름 | 한 줄 역할 | 비고 |
| :-: | :--- | :--- | :--- | :--- |
| 22 | `profile_file` | 경력 프로필 파일(제출본) | 직원이 올린 마크다운 파일 또는 폼 제출본과 버전 관리 | 활성 1건 유지 |
| 23 | `processing_job` | AI 처리 작업(잡) | 파일 1건에 대한 AI 파싱·정규화·그래프 반영 실행 이력 | 재시도·타임아웃 관리 |
| 24 | `source_row` | 원문 행 데이터 | 파싱된 경력기술서의 각 줄(섹션·셀 JSON) 원본 보존 | 근거 추적(NFR-01) |
| 25 | `review_cluster` | HR 묶음 검토 그룹 | 여러 직원이 비슷하게 쓴 미확정 표기를 하나로 묶어 HR 검토 | JEV-75 묶음 검토 |
| 26 | `decision_log` | 정규화 판정·검토 이력 | AI 자동 판정 및 HR 승인/수정/제외의 모든 이력(삭제 없이 누적) | Append-only |
| 27 | `entity_alias` | 표준 별칭 사전 | `저바 → Java`처럼 회사 시드 또는 HR 승인으로 등록된 별칭 사전 | 다음 정규화 재사용 |

### 4. 직원 수행이력 & 전처리 상세 (11개)

| # | 테이블명 | 한국어 이름 | 한 줄 역할 | 비고 |
| :-: | :--- | :--- | :--- | :--- |
| 28 | `profile_career` | 직원 경력 요약 | 직원의 총 경력 연수와 근속연수 (1:1) | 🟡 챗봇 모달 표시 |
| 29 | `employee_job_skillset` | 직원 직무·스킬셋·레벨 | 직원이 가진 스킬셋, 직무등급, 현재 레벨(Lv.1~5) 및 사유 | 🔴+🟡 Neo4j·모달 |
| 30 | `employee_assignment_item` | 조직별 주요 수행업무 | 발령(소속) 기간 중 담당한 주요 업무 텍스트 목록 | 🟡 챗봇 모달 표시 |
| 31 | `participation` | 직원 프로젝트 참여 이력 | 직원의 프로젝트 참여 기간(투입 가능 판단 기준)과 성과 | Neo4j `:PARTICIPATED_IN` |
| 32 | `participation_role` | 프로젝트 참여 시 역할 | 해당 프로젝트 참여에서 맡은 역할 목록 | `participation` 종속 |
| 33 | `participation_skill` | 프로젝트 참여 시 수행 기술 | 해당 프로젝트에서 개인이 직접 사용한 기술과 근거 발췌 | Neo4j `:APPLIED_SKILL` |
| 34 | `employee_skill` | 직원 보유기술 | 직원이 보유한 기술(`MS001~`)과 숙련도(상/중/하) | Neo4j `:HAS_SKILL` |
| 35 | `core_competency` | 핵심역량 문장 | 프로필에 적은 핵심역량 서술 문장 | 🟡 RDB 모달 전용 |
| 36 | `employee_certification` | 직원 보유 자격증 | 직원이 취득한 자격증과 취득일 | Neo4j `:HAS_CERTIFICATION` |
| 37 | `expert_activity` | 전문가 활동 이력 | 사내/대외 강의, 기술자문 등 전문가 활동 기록 | 🟡 RDB 모달 전용 |
| 38 | `award` | 수상 이력 | 사내외 수상명, 수상일, 수여기관, 사유 | 🟡 RDB 모달 전용 |

---

## 자주 반복되는 공통 컬럼 의미

여러 테이블에 공통으로 들어가는 추적·버전 관리 컬럼들입니다.

- **`source_file_id`**: 이 데이터가 어느 프로필 제출본(`profile_file`)에서 나왔는지 추적
- **`source_row_id`**: 이 데이터가 원문의 몇 번째 줄(`source_row`)에서 추출되었는지 추적
- **`decision_id`**: 어떤 AI/HR 정규화 판정(`decision_log`)을 거쳐 확정되었는지 근거 연결
- **`is_active`**: 현재 유효한 데이터인지 여부 (재업로드로 새 버전이 반영되면 이전 파일 단독 데이터는 `false` 처리)
- **`relation_type`**: 수행 사실의 성격 — `DIRECT`(직접 수행), `COLLABORATION`(협업), `MENTION`(단순 언급), `INFERRED`(추정)

---

## 영역별 테이블 상세 설명

---

## 1. 인증 · 조직 (5개)

### 1. `users` (사용자 계정)
서비스에 로그인하는 계정 정보와 역할(`HR`, `TEAM_LEAD`, `PM`)을 관리합니다. 팀장이 로그인했을 때 `employee_id`로 사내 직원과 연결해 본인 팀원만 조회하도록 권한 범위를 잡습니다.

| 컬럼명 | 한국어명 | 타입 | 키/제약 | 설명 |
| :--- | :--- | :--- | :--- | :--- |
| `id` | 사용자 ID | `bigint` | PK, 자동증가 | 시스템 내부 사용자 번호 |
| `email` | 이메일 | `varchar(255)` | NOT NULL, UNIQUE | 로그인 아이디로 쓰는 이메일 |
| `password_hash` | 비밀번호 해시 | `varchar(100)` | NOT NULL | BCrypt 암호화된 비밀번호 |
| `name` | 이름 | `varchar(100)` | NOT NULL | 화면에 표시할 사용자 이름 |
| `role` | 권한 역할 | `varchar(20)` | NOT NULL, CHECK | `HR` \| `TEAM_LEAD` \| `PM` |
| `employee_id` | 연결 구성원 ID | `text` | NULL, UNIQUE, FK → `employee.id` | 사내 구성원 매핑(팀장 권한 판별용) |
| `is_active` | 계정 활성 여부 | `boolean` | NOT NULL, 기본 `true` | HR 삭제(퇴사·정지) 시 `false`. 로그인·토큰 재발급 차단 |
| `deleted_at` | 삭제 일시 | `timestamptz` | NULL | HR이 삭제한 시각 |
| `created_at` | 가입 일시 | `timestamptz` | NOT NULL, 기본 `now()` | 계정 생성 시각 |

---

### 2. `refresh_tokens` (리프레시 토큰)
JWT 액세스 토큰 만료 시 재발급하기 위한 리프레시 토큰 저장소입니다. 토큰 회전(Rotation) 및 로그아웃·탈취 감지 시 즉시 폐기(`revoked = true`)에 사용합니다.

| 컬럼명 | 한국어명 | 타입 | 키/제약 | 설명 |
| :--- | :--- | :--- | :--- | :--- |
| `id` | 토큰 ID | `bigint` | PK, 자동증가 | 토큰 레코드 번호 |
| `user_id` | 사용자 ID | `bigint` | NOT NULL, FK → `users.id` | 토큰 소유자 계정 |
| `token_hash` | 토큰 해시 | `varchar(64)` | NOT NULL, UNIQUE | 원문 대신 SHA-256 해시 저장 |
| `expires_at` | 만료 일시 | `timestamptz` | NOT NULL | 리프레시 토큰 유효 만료 시각 |
| `revoked` | 폐기 여부 | `boolean` | NOT NULL, 기본 `false` | 로그아웃·재발급·재사용 감지 시 `true` |
| `created_at` | 발급 일시 | `timestamptz` | NOT NULL, 기본 `now()` | 토큰 발급 시각 |

---

### 3. `email_verifications` (이메일 인증 코드)
회원가입 전 사내 이메일 본인 확인을 위해 발송한 6자리 인증번호의 만료 시간과 시도 횟수를 저장합니다.

| 컬럼명 | 한국어명 | 타입 | 키/제약 | 설명 |
| :--- | :--- | :--- | :--- | :--- |
| `email` | 인증 이메일 | `varchar(255)` | PK | 인증 대상 이메일 주소 |
| `code_hash` | 인증코드 해시 | `varchar(64)` | NOT NULL | 6자리 숫자 코드의 해시값 |
| `expires_at` | 만료 일시 | `timestamptz` | NOT NULL | 코드 입력 유효 시간 |
| `attempts` | 실패 시도 횟수 | `int` | NOT NULL, 기본 `0` | 5회 초과 입력 방지 카운터 |
| `verified_at` | 인증 완료 일시 | `timestamptz` | NULL | 인증 성공 시각(미완료 시 NULL) |
| `sent_at` | 최근 발송 일시 | `timestamptz` | NOT NULL | 60초 재발송 쿨다운 체크용 |

---

### 4. `team` (팀·조직 마스터)
사내 조직(본부·팀) 표준 테이블입니다. AI가 프로필의 팀명을 정규화할 때 매핑하는 11종 대상 중 하나이며, `leader_employee_id`로 어느 직원이 현재 팀장인지 확인합니다.

| 컬럼명 | 한국어명 | 타입 | 키/제약 | 설명 |
| :--- | :--- | :--- | :--- | :--- |
| `id` | 팀 표준 ID | `text` | PK | `T001` 형태(`^T[0-9]{3,}$`), Neo4j `:Team` |
| `name` | 팀명 | `text` | NOT NULL | 표준 팀 이름 |
| `parent_team_id` | 상위 팀 ID | `text` | NULL, FK → `team.id` | 본부/부문 등 상위 조직(최상위면 NULL) |
| `leader_employee_id` | 팀장 구성원 ID | `text` | NULL, FK → `employee.id` | 이 팀을 맡고 있는 팀장 직원 ID |
| `from_year` | 운영 시작 연도 | `smallint` | NULL | 조직 신설 연도(`standard.yml`) |
| `to_year` | 운영 종료 연도 | `smallint` | NULL | 폐지 연도(현재 운영 중이면 NULL) |

---

### 5. `organization_membership` (발령·소속 이력)
직원이 어느 팀에서 어떤 직책으로 언제부터 언제까지 근무했는지 저장합니다. **팀장이 볼 수 있는 현재 팀원 범위**를 판별하는 정본(SSOT)입니다.

| 컬럼명 | 한국어명 | 타입 | 키/제약 | 설명 |
| :--- | :--- | :--- | :--- | :--- |
| `id` | 소속 이력 ID | `text` | PK | 발령 이력 행 식별자 |
| `employee_id` | 구성원 ID | `text` | NOT NULL, FK → `employee.id` | 소속 직원 |
| `team_id` | 소속 팀 ID | `text` | NOT NULL, FK → `team.id` | 정규화된 소속 팀 |
| `role_in_org` | 조직 내 직책 | `varchar(50)` | NULL | 팀장, 파트장, 팀원 등 |
| `start_date` | 발령 시작일 | `date` | NOT NULL | 팀 소속 시작 날짜 |
| `end_date` | 발령 종료일 | `date` | NULL | 팀 소속 종료 날짜(재직 중이면 NULL) |
| `is_current` | 현재 소속 여부 | `boolean` | NOT NULL, 기본 `false` | 현재 재직 중인 팀이면 `true` |
| `is_primary` | 주 소속 여부 | `boolean` | NOT NULL, 기본 `true` | 겸직 시 주 소속 팀 구분 |
| `decision_id` | 판정 근거 ID | `text` | NULL, FK → `decision_log.id` | 팀명 정규화 판정 근거(시드/수동 입력 시 NULL) |
| `source_file_id` | 출처 파일 ID | `text` | NULL, FK → `profile_file.id` | 이 행이 추출된 경력 파일 |
| `is_active` | 활성 여부 | `boolean` | NOT NULL, 기본 `true` | 재업로드로 대체되면 이전 파일 단독 이력은 `false` |

---

## 2. 표준 엔티티 마스터 & 프로젝트 공식 관계 (16개)

### 6. `employee` (사내 구성원)
인재 검색과 그래프의 중심이 되는 직원 마스터 테이블입니다. Neo4j의 `:Employee` 노드로 투영됩니다.

| 컬럼명 | 한국어명 | 타입 | 키/제약 | 설명 |
| :--- | :--- | :--- | :--- | :--- |
| `id` | 구성원 ID | `text` | PK | 사내 직원 식별자(예: `P04`) |
| `display_name` | 표시 이름 | `text` | NOT NULL | 직원 성명 |
| `current_team_id` | 현재 팀 ID(캐시) | `text` | NULL, FK → `team.id` | 화면 표시용 캐시(권한 판별은 `organization_membership` 기준) |
| `current_job_id` | 대표 직무 ID | `text` | NULL, FK → `job.id` | HR이 지정한 대표 직무(경력기술서에서 정규화된 `employee_job_skillset`과 별개) |
| `position` | 직책 | `varchar(50)` | NULL | HR이 지정한 직책 |

---

### 7. `client` (고객사 마스터)
프로젝트 발주처·고객사 표준 사전입니다. AI 정규화 11종 대상이며 Neo4j `:Client` 노드가 됩니다.

| 컬럼명 | 한국어명 | 타입 | 키/제약 | 설명 |
| :--- | :--- | :--- | :--- | :--- |
| `id` | 고객사 표준 ID | `text` | PK | `C01` 형태(`^C[0-9]{2,}$`) |
| `name` | 표준 고객사명 | `text` | NOT NULL | 공식 고객사 명칭 |
| `legal_name` | 법인명 | `text` | NULL | 주식회사 포함 공식 법인명 |
| `english_abbreviation` | 영문 약어 | `text` | NULL | 예: `KB`, `SKT` 등 |
| `group_name` | 그룹사명 | `text` | NULL | 소속 대기업 그룹명 |

---

### 8. `project` (프로젝트 마스터)
사내·외부 수행 프로젝트의 공식 표준 목록입니다. 동명 프로젝트가 실제로 존재(35건)하므로 `name`에 UNIQUE 제약을 두지 않습니다.

| 컬럼명 | 한국어명 | 타입 | 키/제약 | 설명 |
| :--- | :--- | :--- | :--- | :--- |
| `id` | 프로젝트 표준 ID | `text` | PK | `P0001` 형태(`^P[0-9]{4,}$`), Neo4j `:Project` |
| `name` | 프로젝트명 | `text` | NOT NULL | 공식 프로젝트 명칭(동명 허용) |
| `program_key` | 사업군 묶음 키 | `text` | NULL | 1차·2차 등 동일 사업군 묶기용 키 |
| `business_type` | 사업 유형 | `text` | NOT NULL, CHECK | `구축` \| `고도화` \| `운영` |
| `stage` | 사업 차수 | `text` | NULL | `1차`, `2차` 등 단계 구분 |
| `project_year` | 기준 연도 | `int` | NOT NULL | 프로젝트 수행 기준 연도 |
| `contract_start_month` | 계약 시작월 | `char(7)` | NOT NULL | `YYYY-MM` 형식(`standard.yml start_date`) |
| `contract_end_month` | 계약 종료월 | `char(7)` | NULL | `YYYY-MM` 형식(`standard.yml end_date`) |
| `is_internal` | 사내 프로젝트 여부 | `boolean` | NOT NULL, 기본 `false` | 대외 고객 사업이 아닌 사내 과제면 `true` |

---

### 9. `domain` (산업 도메인 마스터)
금융, 제조, 공공, 유통 등 프로젝트의 산업 영역 표준 사전입니다.

| 컬럼명 | 한국어명 | 타입 | 키/제약 | 설명 |
| :--- | :--- | :--- | :--- | :--- |
| `id` | 도메인 표준 ID | `text` | PK | `D01` 형태(`^D[0-9]{2,}$`), Neo4j `:Domain` |
| `name` | 도메인명 | `text` | NOT NULL, UNIQUE | 산업군 표준 명칭 |

---

### 10. `role` (프로젝트 역할 마스터)
프로젝트에서 수행하는 직책·역할(PM, PL, AA, 개발자 등) 표준 사전입니다.

| 컬럼명 | 한국어명 | 타입 | 키/제약 | 설명 |
| :--- | :--- | :--- | :--- | :--- |
| `id` | 역할 표준 ID | `text` | PK | `R01` 형태(`^R[0-9]{2,}$`), Neo4j `:Role` |
| `name` | 역할명 | `text` | NOT NULL, UNIQUE | 프로젝트 역할 표준 명칭 |

---

### 11. `skill` (표준 기술 마스터)
프로젝트 수행 기술(Java, Kubernetes, PostgreSQL 등 530여 종) 표준 사전입니다.

| 컬럼명 | 한국어명 | 타입 | 키/제약 | 설명 |
| :--- | :--- | :--- | :--- | :--- |
| `id` | 기술 표준 ID | `text` | PK | `S001` 형태(`^S[0-9]{3,}$`), Neo4j `:Skill` |
| `name` | 표준 기술명 | `text` | NOT NULL | 공식 기술 명칭 |
| `kind` | 기술 분류 | `text` | NOT NULL | 언어, 프레임워크, DB 등 15종 분류 |
| `korean_names` | 운영 한글 별칭 | `jsonb` | NOT NULL, 기본 `[]` | 운영 환경용 한글 표기 목록(평가 누수 방지로 가상 변형표 미적재) |
| `vendor_skill_id` | 상위/벤더 기술 ID | `text` | NULL, FK → `skill.id` | 벤더·상위 기술 계층 연결(현재 미사용) |
| `owner_client_id` | 소유 고객사 ID | `text` | NULL, FK → `client.id` | 특정 고객사 전용 솔루션일 경우 연결(현재 미사용) |

---

### 12. `tech_category` (보유기술 분류 마스터)
`standard.yml`의 보유기술 분류 55종(`TC01~TC55`)을 담는 사전 테이블입니다.

| 컬럼명 | 한국어명 | 타입 | 키/제약 | 설명 |
| :--- | :--- | :--- | :--- | :--- |
| `id` | 기술 분류 ID | `text` | PK | `TC01~TC55` (`^TC[0-9]{2,}$`) |
| `category` | 분류명 | `text` | NOT NULL, UNIQUE | 예: `AA_Design` 등 보유기술 카테고리명 |

---

### 13. `tech_category_skillset` (보유기술 분류-스킬셋 매핑)
어떤 보유기술 분류(`tech_category`)가 어떤 스킬셋(`skillset`)에 속하는지 연결하는 다대다 매핑 테이블입니다.

| 컬럼명 | 한국어명 | 타입 | 키/제약 | 설명 |
| :--- | :--- | :--- | :--- | :--- |
| `tech_category_id` | 기술 분류 ID | `text` | PK, FK → `tech_category.id` | 보유기술 분류 |
| `skillset_id` | 스킬셋 ID | `text` | PK, FK → `skillset.id` | 연관 스킬셋 |

---

### 14. `member_skill_catalog` (구성원 보유기술 카탈로그)
직원 프로필의 "보유기술" 섹션에 적히는 기술 및 업무역량 표준 사전(`MS001~MS162`)입니다. 같은 기술명이라도 카테고리가 다르면 별도 ID를 가지며, 프로젝트 기술(`skill`)과 대응되는 항목은 `skill_id`로 이어져 "기술 경험자 통합 검색"에 쓰입니다.

| 컬럼명 | 한국어명 | 타입 | 키/제약 | 설명 |
| :--- | :--- | :--- | :--- | :--- |
| `id` | 보유기술 카탈로그 ID | `text` | PK | `MS001~MS162` (`^MS[0-9]{3,}$`) |
| `skill_name` | 보유기술명 | `text` | NOT NULL, UNIQUE(조합) | 기술 또는 업무역량 명칭 |
| `tech_category_id` | 기술 분류 ID | `text` | NOT NULL, UNIQUE(조합), FK → `tech_category.id` | 소속 보유기술 카테고리 |
| `skill_id` | 표준 기술 연결 ID | `text` | NULL, FK → `skill.id` | `skill(S001~)`과 동일 기술일 때 연결(업무역량 전용은 NULL) |

---

### 15. `job` (직무 마스터)
사내 공식 직무 체계 표준 목록입니다.

| 컬럼명 | 한국어명 | 타입 | 키/제약 | 설명 |
| :--- | :--- | :--- | :--- | :--- |
| `id` | 직무 표준 ID | `text` | PK | `J01` 형태(`^J[0-9]{2,}$`), Neo4j `:Job` |
| `name` | 직무명 | `text` | NOT NULL, UNIQUE | 표준 직무 이름 |
| `job_definition` | 직무 정의 | `text` | NULL | 직무에 대한 표준 설명 텍스트 |

---

### 16. `job_grade` (직무등급 마스터)
직원의 역량 등급 5단계(`G1~G5`: Associate ~ Master) 표준 테이블입니다.

| 컬럼명 | 한국어명 | 타입 | 키/제약 | 설명 |
| :--- | :--- | :--- | :--- | :--- |
| `id` | 직무등급 ID | `text` | PK | `G1`~`G5` (`^G[1-5]$`), Neo4j `:JobGrade` |
| `name` | 등급명 | `text` | NOT NULL, UNIQUE | `Associate` \| `Pro` \| `Specialist` \| `Expert` \| `Master` |
| `sort_order` | 정렬 순서 | `int` | NOT NULL | 비교·정렬용 숫자(`1`~`5`) |

---

### 17. `skillset` (스킬셋 마스터)
각 직무(`job`) 아래에 속하는 세부 전문 분야(스킬셋) 표준 목록입니다.

| 컬럼명 | 한국어명 | 타입 | 키/제약 | 설명 |
| :--- | :--- | :--- | :--- | :--- |
| `id` | 스킬셋 표준 ID | `text` | PK | `SS01` 형태(`^SS[0-9]{2,}$`), Neo4j `:Skillset` |
| `job_id` | 상위 직무 ID | `text` | NOT NULL, FK → `job.id` | 이 스킬셋이 속한 직무 |
| `name` | 스킬셋명 | `text` | NOT NULL | 표준 스킬셋 명칭 |
| `skillset_scope` | 스킬셋 역할 범위 | `text` | NULL | 해당 스킬셋의 표준 수행 범위 설명 |

---

### 18. `certification_master` (자격증 마스터)
자격증 표준 사전입니다. 발급기관(`issuer`)은 자격증 마스터에 고정 종속되어 AI가 발급기관을 따로 판정하지 않습니다.

| 컬럼명 | 한국어명 | 타입 | 키/제약 | 설명 |
| :--- | :--- | :--- | :--- | :--- |
| `id` | 자격증 표준 ID | `text` | PK | `CE001` 형태(`^CE[0-9]{3,}$`), Neo4j `:Certification` |
| `name` | 자격증명 | `text` | NOT NULL | 공식 자격증 명칭 |
| `cert_type` | 자격증 유형 | `text` | NOT NULL, CHECK | `국가인증` \| `국제인증` \| `Vendor인증` \| `기타` |
| `issuer` | 발급기관 | `text` | NOT NULL | 자격증 발급 기관명 |

---

### 19. `project_client` (프로젝트-고객사 공식 관계)
프로젝트와 고객사 간의 공식 관계(최종 고객사 또는 계약 주체)를 **근거 출처별(`SEED` 또는 `HR_CONFIRMED`)로 한 행씩** 저장합니다. 회사 시드와 HR 승인 근거가 동시에 있을 때 한쪽이 철회되어도 다른 근거가 남아 관계가 유지됩니다.

| 컬럼명 | 한국어명 | 타입 | 키/제약 | 설명 |
| :--- | :--- | :--- | :--- | :--- |
| `id` | 근거 레코드 ID | `bigint` | PK, 자동증가 | 공식 관계 근거 1건의 식별자 |
| `project_id` | 프로젝트 ID | `text` | NOT NULL, FK → `project.id` | 대상 프로젝트 |
| `client_id` | 고객사 ID | `text` | NOT NULL, FK → `client.id` | 연결된 고객사 |
| `relationship_kind` | 관계 유형 | `text` | NOT NULL, CHECK | `FINAL_CUSTOMER`(최종 고객사) \| `CONTRACTING_PARTY`(계약 주체) |
| `source` | 근거 출처 | `varchar(30)` | NOT NULL, CHECK | `SEED`(회사 표준 적재) \| `HR_CONFIRMED`(HR 공식 승인) |
| `decision_id` | HR 승인 판정 ID | `text` | NULL, 복합 FK → `decision_log` | `HR_CONFIRMED`일 때 필수, `SEED`일 때 NULL |
| `source_file_id` | 승인 근거 파일 ID | `text` | NULL, FK → `profile_file.id` | HR 승인 시 원문이 있던 파일(재업로드로 자동 철회 안 됨) |
| `is_active` | 근거 유효 여부 | `boolean` | NOT NULL, 기본 `true` | HR 철회 시 `false`; 활성 근거 1건 이상이면 관계 존재로 조회 |

---

### 20. `project_domain` (프로젝트-도메인 공식 관계)
프로젝트가 어떤 산업 도메인에 속하는지 회사 표준(`SEED`) 또는 HR 승인(`HR_CONFIRMED`) 근거별로 기록합니다. Neo4j `:IN_DOMAIN`으로 투영됩니다.

| 컬럼명 | 한국어명 | 타입 | 키/제약 | 설명 |
| :--- | :--- | :--- | :--- | :--- |
| `id` | 근거 레코드 ID | `bigint` | PK, 자동증가 | 공식 관계 근거 1건의 식별자 |
| `project_id` | 프로젝트 ID | `text` | NOT NULL, FK → `project.id` | 대상 프로젝트 |
| `domain_id` | 도메인 ID | `text` | NOT NULL, FK → `domain.id` | 연결된 산업 도메인 |
| `source` | 근거 출처 | `varchar(30)` | NOT NULL, CHECK | `SEED` \| `HR_CONFIRMED` |
| `decision_id` | HR 승인 판정 ID | `text` | NULL, 복합 FK → `decision_log` | `HR_CONFIRMED`일 때 필수, `SEED`일 때 NULL |
| `source_file_id` | 승인 근거 파일 ID | `text` | NULL, FK → `profile_file.id` | HR 승인 근거 원문 파일 |
| `is_active` | 근거 유효 여부 | `boolean` | NOT NULL, 기본 `true` | 활성 근거 1건 이상이면 공식 관계로 노출 |

---

### 21. `project_skill` (프로젝트-기술 공식 관계)
프로젝트 차원에서 공식 사용된 기술을 근거별로 저장합니다. **주의**: 프로젝트 전체 기술만으로 개인에게 기술을 자동 부여하지 않으며, 개인 기술은 `participation_skill`·`employee_skill`에서 판단합니다.

| 컬럼명 | 한국어명 | 타입 | 키/제약 | 설명 |
| :--- | :--- | :--- | :--- | :--- |
| `id` | 근거 레코드 ID | `bigint` | PK, 자동증가 | 공식 관계 근거 1건의 식별자 |
| `project_id` | 프로젝트 ID | `text` | NOT NULL, FK → `project.id` | 대상 프로젝트 |
| `skill_id` | 기술 ID | `text` | NOT NULL, FK → `skill.id` | 프로젝트 사용 기술 |
| `evidence` | 근거 상세 JSON | `jsonb` | NOT NULL | 출처·발췌 등 구조화 근거 데이터 |
| `source` | 근거 출처 | `varchar(30)` | NOT NULL, CHECK | `SEED` \| `HR_CONFIRMED` |
| `decision_id` | HR 승인 판정 ID | `text` | NULL, 복합 FK → `decision_log` | `HR_CONFIRMED`일 때 필수, `SEED`일 때 NULL |
| `source_file_id` | 승인 근거 파일 ID | `text` | NULL, FK → `profile_file.id` | HR 승인 근거 원문 파일 |
| `is_active` | 근거 유효 여부 | `boolean` | NOT NULL, 기본 `true` | 활성 근거 여부 |

---

## 3. 경력 입력 · 정규화 · HR 묶음 검토 · 별칭 (6개)

### 22. `profile_file` (경력 프로필 파일·제출본)
직원이 업로드한 마크다운(`.md`) 경력기술서 또는 웹 폼 제출본을 버전별로 관리합니다. 직원당 **활성(`is_active = true`) 파일은 최대 1개**만 허용되며, 실패하지 않은 동일 내용(`sha256`) 중복 업로드를 DB 인덱스로 차단합니다.

| 컬럼명 | 한국어명 | 타입 | 키/제약 | 설명 |
| :--- | :--- | :--- | :--- | :--- |
| `id` | 파일 ID | `text` | PK | 제출본 식별자 |
| `employee_id` | 대상 구성원 ID | `text` | NOT NULL, FK → `employee.id` | 경력의 주인인 직원 |
| `input_kind` | 입력 방식 | `varchar(20)` | NOT NULL, CHECK | `MARKDOWN`(파일 업로드) \| `FORM`(직접 폼 입력) |
| `file_name` | 파일명 | `text` | NULL | 업로드한 원본 파일 이름 |
| `storage_path` | 저장소 경로 | `text` | NULL | 오브젝트 스토리지/디스크 경로(`FORM` 입력 시 NULL) |
| `sha256` | 파일 해시 | `varchar(64)` | NOT NULL | 동일 내용 중복 제출 방지용 SHA-256 |
| `version` | 버전 번호 | `int` | NOT NULL, UNIQUE(조합) | 직원별 제출 버전(1, 2, 3...) |
| `status` | 처리 상태 | `varchar(30)` | NOT NULL, CHECK | `QUEUED` \| `PROCESSING` \| `REVIEW_REQUIRED` \| `COMPLETED` \| `FAILED` |
| `is_active` | 현재 활성 버전 여부 | `boolean` | NOT NULL, 기본 `false` | 그래프 반영 성공 후 최신 버전을 `true`로 전환(직원당 최대 1건) |
| `uploaded_by` | 업로더 계정 ID | `bigint` | NOT NULL, FK → `users.id` | 파일을 올린 사용자 |
| `uploaded_at` | 업로드 일시 | `timestamptz` | NOT NULL, 기본 `now()` | 제출 시각 |

---

### 23. `processing_job` (AI 처리 작업)
`profile_file` 1건에 대해 AI 서버로 보낸 파싱·정규화 요청과 Neo4j 그래프 동기화 상태를 추적합니다. 재시도 회차(`attempt`), 15분 타임아웃(`deadline_at`), 콜백 멱등성(`result_payload_sha256`), LLM 토큰/비용 통계(`usage_metrics`)까지 관리합니다.

| 컬럼명 | 한국어명 | 타입 | 키/제약 | 설명 |
| :--- | :--- | :--- | :--- | :--- |
| `id` | 처리 잡 ID | `text` | PK | 비동기 작업 식별자 |
| `file_id` | 대상 파일 ID | `text` | NOT NULL, FK → `profile_file.id` | 처리 중인 프로필 제출본 |
| `attempt` | 시도 회차 | `int` | NOT NULL | 최초 1, 재시도 시 2, 3... |
| `auto_retry_count` | 자동 재시도 횟수 | `int` | NOT NULL, 기본 `0` | 일시 장애 자동 재시도 누적 횟수(API-019·020 `autoRetryCount`) |
| `status` | AI 처리 상태 | `varchar(20)` | NOT NULL, CHECK | `QUEUED` \| `RUNNING` \| `SUCCEEDED` \| `FAILED` |
| `graph_sync_status` | 그래프 동기화 상태 | `varchar(20)` | NOT NULL, CHECK | `NOT_REQUESTED` \| `PENDING` \| `RUNNING` \| `SYNCED` \| `FAILED` \| `SUPERSEDED` |
| `catalog_version` | 표준 사전 버전 | `text` | NOT NULL | 잡 생성 시점의 `standard.yml` 버전 |
| `policy_version` | 판정 정책 버전 | `text` | NOT NULL | 적용된 정규화/신뢰도 정책 버전 |
| `model_version` | AI 모델 버전 | `text` | NULL | 실행에 사용된 Jev/LLM 모델 버전 |
| `deadline_at` | 타임아웃 기준 시각 | `timestamptz` | NOT NULL | 접수 시각 + 15분(초과 시 실패 처리) |
| `graph_target_revision` | 목표 그래프 리비전 | `int` | NOT NULL, 기본 `1` | 반영해야 할 최신 리비전 번호 |
| `graph_applied_revision` | 반영 완료 리비전 | `int` | NULL | Neo4j에 실제 반영된 리비전(구버전 덮어쓰기 방지) |
| `result_payload_sha256` | 결과 페이로드 해시 | `varchar(64)` | NULL | AI 콜백 중복 수신 판별용(같으면 200 멱등, 다르면 409 충돌) |
| `failure_stage` | 실패 단계 | `varchar(30)` | NULL, CHECK | `PARSE` \| `PREPROCESS` \| `JUDGE` \| `RETRY` \| `OUTPUT` \| `SAVE` |
| `failure_code` | 실패 코드 | `text` | NULL | 시스템 오류 코드 |
| `failure_message` | 실패 메시지 | `text` | NULL | 상세 오류 설명 |
| `failure_retryable` | 재시도 가능 여부 | `boolean` | NULL | 재시도 버튼 노출 판단용 |
| `usage_metrics` | LLM 사용량 통계 | `jsonb` | NULL | 호출 수, 입출력 토큰, 비용, 소요시간(ms) |
| `started_at` | 시작 일시 | `timestamptz` | NULL | 처리 시작 시각 |
| `finished_at` | 종료 일시 | `timestamptz` | NULL | 완료 또는 실패 시각 |

---

### 24. `source_row` (원문 행 데이터)
파싱된 경력기술서의 각 행을 원문 그대로 보존합니다. 검색 결과나 HR 검토 화면에서 "원래 경력기술서 어느 줄에 뭐라고 적혀 있었는지" 근거를 보여줄 때 씁니다.

| 컬럼명 | 한국어명 | 타입 | 키/제약 | 설명 |
| :--- | :--- | :--- | :--- | :--- |
| `id` | 원문 행 ID | `text` | PK | 원문 행 고유 식별자 |
| `file_id` | 출처 파일 ID | `text` | NOT NULL, UNIQUE(조합), FK → `profile_file.id` | 소속 프로필 파일 |
| `employee_id` | 구성원 ID | `text` | NOT NULL, FK → `employee.id` | 해당 직원 |
| `line` | 줄 번호 | `int` | NOT NULL, UNIQUE(조합) | 파일 내 행 순번 |
| `section` | 대분류 섹션 | `text` | NOT NULL | 예: `프로젝트 경력`, `보유기술`, `자격증` |
| `subsection` | 소분류 섹션 | `text` | NULL | 하위 표·섹션 구분 |
| `cells` | 행 원문 데이터 | `jsonb` | NOT NULL | 파싱된 셀 key-value 원문 JSON |

---

### 25. `review_cluster` (HR 묶음 검토 그룹)
여러 직원의 경력기술서에서 동일·유사하게 나온 미확정 표기(예: `저바` 12건)를 하나의 검토 단위로 묶어 HR이 한 번에 승인(`CONFIRMED`) 또는 제외(`EXCLUDED`)할 수 있게 합니다.

| 컬럼명 | 한국어명 | 타입 | 키/제약 | 설명 |
| :--- | :--- | :--- | :--- | :--- |
| `id` | 검토 그룹 ID | `text` | PK | 묶음 검토 식별자 |
| `entity_type` | 엔티티 유형 | `varchar(30)` | NOT NULL, UNIQUE(조합), CHECK | JEV-87 판정 대상 11종 (`CLIENT`, `PROJECT`, `SKILL` 등) |
| `cluster_key` | 묶음 기준 키 | `text` | NOT NULL, UNIQUE(조합) | 정규화된 묶음 키(프로젝트는 고객사 문맥 포함) |
| `representative_text` | 대표 원문 표기 | `text` | NOT NULL | HR 화면에 대표로 보여줄 표기 |
| `mention_count` | 언급 건수 | `int` | NOT NULL | 이 묶음에 포함된 전체 원문 언급 수 |
| `employee_count` | 관련 직원 수 | `int` | NOT NULL | 이 표기를 사용한 직원 수 |
| `status` | 검토 상태 | `varchar(20)` | NOT NULL | `PENDING`(대기) → `CONFIRMED`(확정) \| `EXCLUDED`(제외) |
| `resolved_standard_id` | 확정된 표준 ID | `text` | NULL | HR이 매핑한 표준 마스터 ID(앱 레이어에서 실존 검증) |
| `resolved_by` | 처리 HR 계정 ID | `bigint` | NULL, FK → `users.id` | 검토 완료한 HR 사용자 |
| `resolved_at` | 처리 일시 | `timestamptz` | NULL | 확정/제외 처리 시각 |
| `version` | 낙관적 락 버전 | `int` | NOT NULL, 기본 `1` | 동시 검토 충돌 방지용 버전 |

---

### 26. `decision_log` (정규화 판정·검토 이력)
원문 표기 하나하나에 대해 AI가 어떻게 판정했는지, HR이 어떻게 승인·수정·제외했는지를 **삭제 없이 계속 쌓는(append-only)** 핵심 감사 테이블입니다. 최신 판정(`is_latest = true`)은 원문 항목당 딱 1건만 유지됩니다.

| 컬럼명 | 한국어명 | 타입 | 키/제약 | 설명 |
| :--- | :--- | :--- | :--- | :--- |
| `id` | 판정 ID | `text` | PK | 판정 이력 1건의 식별자 |
| `job_id` | 처리 잡 ID | `text` | NULL, FK → `processing_job.id` | 이 판정을 만든 AI 처리 잡(HR 수동 판정은 NULL 가능) |
| `source_row_id` | 원문 행 ID | `text` | NOT NULL, FK → `source_row.id` | 판정 대상이 나온 원문 행 |
| `review_cluster_id` | 묶음 검토 ID | `text` | NULL, FK → `review_cluster.id` | 연결된 HR 묶음 검토 그룹 |
| `mention_id` | 언급 식별자 | `text` | NOT NULL | `{sourceRowId}:{source_field}:{fragment_index}` 형태 |
| `source_field` | 원문 필드명 | `text` | NOT NULL | 행 내에서 판정한 컬럼(예: `client`, `skills`) |
| `fragment_index` | 조각 순번 | `int` | NULL | 쉼표로 나뉜 여러 기술 중 몇 번째 항목인지 |
| `raw_text` | 원문 표기 | `text` | NOT NULL | 직원이 실제로 적은 원본 문자열 |
| `entity_type` | 엔티티 유형 | `varchar(30)` | NOT NULL | JEV-87 판정 대상 11종 |
| `standard_id` | 매핑 표준 ID | `text` | NULL | 판정된 표준 마스터 ID(미확정·제외 시 NULL) |
| `status` | 판정 상태 | `varchar(30)` | NOT NULL, CHECK | `AUTO_CONFIRMED` \| `REVIEW_REQUIRED` \| `HR_CONFIRMED` \| `EXCLUDED` |
| `hr_reason` | HR 검토 요청 사유 | `varchar(30)` | NULL, CHECK | `NEW` \| `UNDECIDABLE` \| `LOW_CONFIDENCE` \| `ERROR` |
| `method` | 판정 방식 | `varchar(30)` | NOT NULL, CHECK | `ALIAS` \| `RULE` \| `JEV` \| `JEV_RETRY` \| `ERROR` \| `HR` |
| `confidence` | 확신도 | `numeric(5,4)` | NULL | AI 모델 신뢰도 점수(`0.0000`~`1.0000`) |
| `initial_model_decision` | 1차 모델 판정 | `text` | NULL | 재시도 전 최초 AI 판정 기록 |
| `model_version` | 판정 모델 버전 | `text` | NULL | 판정에 쓰인 모델 버전 |
| `candidate_ids` | 후보 목록 JSON | `jsonb` | NOT NULL, 기본 `[]` | AI 제안 후보 및 상위 검색 후보 리스트 |
| `evidence_sentence` | 판정 근거 문장 | `text` | NULL | 왜 이렇게 판정했는지 보여주는 근거 문장(NFR-01) |
| `reason` | 판정/수정 사유 | `text` | NULL | AI 판정 이유 또는 HR 수정 메모 |
| `actor_user_id` | 처리자 계정 ID | `bigint` | NULL, FK → `users.id` | HR 승인/수정 시 필수 |
| `previous_decision_id` | 이전 판정 ID | `text` | NULL, FK → `decision_log.id` | 수정·되돌리기 이력 체인 연결 |
| `is_latest` | 최신 판정 여부 | `boolean` | NOT NULL, 기본 `true` | 동일 언급의 현재 유효 판정(부분 UNIQUE) |
| `created_at` | 기록 일시 | `timestamptz` | NOT NULL, 기본 `now()` | 판정 생성 시각 |
| `approved_project_id` | 공식 관계 승인 프로젝트 ID | `text` | NULL, FK → `project.id` | HR이 단순 명칭 확인이 아니라 **프로젝트 공식 관계**까지 승인한 경우 대상 프로젝트 지정 |
| `approved_client_kind` | 승인 고객사 관계 유형 | `text` | NULL, CHECK | 위 항목이 고객사(`CLIENT`)일 때 `FINAL_CUSTOMER` \| `CONTRACTING_PARTY` |

---

### 27. `entity_alias` (표준 별칭 사전)
`저바 → Java`처럼 비표준 표기를 표준 ID로 바로 변환하기 위한 별칭 사전입니다. **회사 표준(`SEED`) 또는 HR 승인(`HR_CONFIRMED`)으로만 등록**되며, AI 자동 판정만으로는 별칭을 만들지 못하도록 DB 제약이 걸려 있습니다.

| 컬럼명 | 한국어명 | 타입 | 키/제약 | 설명 |
| :--- | :--- | :--- | :--- | :--- |
| `id` | 별칭 ID | `text` | PK | 별칭 레코드 식별자 |
| `entity_type` | 엔티티 유형 | `varchar(30)` | NOT NULL | JEV-87 판정 대상 11종 |
| `standard_id` | 대상 표준 ID | `text` | NOT NULL | 매핑될 공식 마스터 ID |
| `alias_text` | 별칭 원문 | `text` | NOT NULL | 화면 표시용 별칭 문자열 |
| `lookup_key` | 검색 정규화 키 | `text` | NOT NULL, UNIQUE(조합) | 공백·대소문자 정리된 빠른 조회 키 |
| `context_key` | 문맥 키 | `text` | NOT NULL, 기본 `''`, UNIQUE(조합) | 프로젝트처럼 고객사 문맥이 필요한 경우 구분 키 |
| `source` | 등록 출처 | `varchar(30)` | NOT NULL, CHECK | `SEED`(회사 시드) \| `HR_CONFIRMED`(HR 승인) |
| `confidence` | 신뢰도 | `numeric(5,4)` | NULL | 별칭 신뢰도 |
| `decision_id` | HR 승인 근거 ID | `text` | NULL, 복합 FK → `decision_log` | `HR_CONFIRMED`일 때 필수, `SEED`일 때 NULL |
| `cluster_id` | 원본 검토 그룹 ID | `text` | NULL, FK → `review_cluster.id` | 묶음 검토로 생성된 경우 연결 |
| `is_active` | 활성 여부 | `boolean` | NOT NULL, 기본 `true` | 활성 별칭 중 `(entity_type, lookup_key, context_key)` 유일 |
| `deactivated_at` | 비활성화 일시 | `timestamptz` | NULL | 정정·철회로 별칭을 내린 시각 |
| `created_at` | 등록 일시 | `timestamptz` | NOT NULL, 기본 `now()` | 별칭 등록 시각 (목록 정렬) |

> 별칭·표준이 바뀔 때마다 단일 행 메타 테이블 `standard_catalog_meta.catalog_version`을 올립니다 (API-011·013·014 응답 `catalogVersion`, AI 내보내기 API-049 `version`). 업무 데이터가 아닌 운영 메타라 위 38개 목록에는 넣지 않았습니다.

---

## 4. 직원 수행이력 & 전처리 상세 (11개)

### 28. `profile_career` (직원 경력 요약)
직원 1명당 1행으로 전체 경력 연수와 현 회사 근속연수를 저장합니다. 챗봇 프로필 모달 상단 요약에 사용합니다.

| 컬럼명 | 한국어명 | 타입 | 키/제약 | 설명 |
| :--- | :--- | :--- | :--- | :--- |
| `employee_id` | 구성원 ID | `text` | PK, FK → `employee.id` | 직원과 1:1 매핑 |
| `total_years` | 전체 경력(년) | `numeric(4,1)` | NULL | 예: `12.5`년 |
| `tenure_years` | 근속연수(년) | `numeric(4,1)` | NULL | 현 회사 재직 기간(예: `6.3`년) |
| `source_row_id` | 원문 행 ID | `text` | NULL, FK → `source_row.id` | 추출된 원문 행 |
| `source_file_id` | 출처 파일 ID | `text` | NULL, FK → `profile_file.id` | 최신 반영 프로필 파일 |

---

### 29. `employee_job_skillset` (직원 직무·스킬셋·레벨)
경력기술서의 두 직무 표(`profile_job`, `member_job`)를 통합해 직원이 보유한 스킬셋, 직무등급, 현재 레벨(Lv.1~5), 레벨 사유를 저장합니다. 직무(`job`)는 `skillset.job_id`를 통해 연결됩니다.

| 컬럼명 | 한국어명 | 타입 | 키/제약 | 설명 |
| :--- | :--- | :--- | :--- | :--- |
| `id` | 직무·스킬셋 이력 ID | `text` | PK | 레코드 식별자 |
| `employee_id` | 구성원 ID | `text` | NOT NULL, FK → `employee.id` | 대상 직원 |
| `job_grade_id` | 직무등급 ID | `text` | NOT NULL, FK → `job_grade.id` | 정규화된 등급(`G1~G5`) |
| `skillset_id` | 스킬셋 ID | `text` | NOT NULL, FK → `skillset.id` | 정규화된 스킬셋(`SS01~`) |
| `source_kind` | 원본 표 출처 | `varchar(20)` | NOT NULL, 기본 `MERGED`, CHECK | `PROFILE_JOB` \| `MEMBER_JOB` \| `MERGED` |
| `level` | 현재 스킬셋 레벨 | `int` | NOT NULL | 현재 숙련 레벨(`1`~`5`) |
| `career_months` | 직무별 경력(개월) | `int` | NULL | 해당 스킬셋/직무 수행 개월 수 |
| `granted_date` | 스킬셋 부여일 | `date` | NULL | 레벨/스킬셋 부여 일자 |
| `description` | 수행 내용 설명 | `text` | NULL | 챗봇 모달 표시용 설명 텍스트 |
| `level_reason` | 레벨 산정 사유 | `text` | NULL | 해당 레벨을 받은 근거 설명 |
| `evidence` | 병합 근거 JSON | `jsonb` | NOT NULL | 병합된 양쪽 원문 행·필드별 판정 ID 보존 |
| `source_row_id` | 대표 원문 행 ID | `text` | NULL, FK → `source_row.id` | 대표 원문 위치 |
| `decision_id` | 판정 근거 ID | `text` | NULL, FK → `decision_log.id` | 스킬셋/등급 정규화 판정 |
| `source_file_id` | 출처 파일 ID | `text` | NULL, FK → `profile_file.id` | 출처 프로필 파일 |
| `is_active` | 활성 여부 | `boolean` | NOT NULL, 기본 `true` | 재업로드 대체 시 비활성화 |

---

### 30. `employee_assignment_item` (조직별 주요 수행업무)
특정 팀 소속(`organization_membership`) 기간 동안 수행했던 주요 업무 항목 텍스트를 저장합니다. 챗봇 프로필 상세 모달 표시용입니다.

| 컬럼명 | 한국어명 | 타입 | 키/제약 | 설명 |
| :--- | :--- | :--- | :--- | :--- |
| `id` | 수행업무 ID | `text` | PK | 항목 식별자 |
| `membership_id` | 소속 이력 ID | `text` | NOT NULL, FK → `organization_membership.id` | 어느 팀 소속 때의 업무인지 연결 |
| `assignment_item` | 수행업무 내용 | `text` | NOT NULL | 담당 업무·역할 설명 문장 |
| `source_row_id` | 원문 행 ID | `text` | NULL, FK → `source_row.id` | 출처 원문 행 |
| `source_file_id` | 출처 파일 ID | `text` | NULL, FK → `profile_file.id` | 출처 프로필 파일 |
| `is_active` | 활성 여부 | `boolean` | NOT NULL, 기본 `true` | 재업로드 대체 시 비활성화 |

---

### 31. `participation` (직원 프로젝트 참여 이력)
직원이 어떤 프로젝트에 언제부터 언제까지 참여했는지 기록하는 핵심 테이블입니다. Neo4j `:PARTICIPATED_IN` 관계로 투영되며, **PM의 투입 가능 여부 조회 기준**이 됩니다(월 단위만 적힌 원문은 `start_month`/`end_month`에 보존해 "확인 필요" 판단에 활용).

| 컬럼명 | 한국어명 | 타입 | 키/제약 | 설명 |
| :--- | :--- | :--- | :--- | :--- |
| `id` | 참여 이력 ID | `text` | PK | 직원-프로젝트 참여 1건 식별자 |
| `employee_id` | 구성원 ID | `text` | NOT NULL, FK → `employee.id` | 참여 직원 |
| `project_id` | 프로젝트 ID | `text` | NOT NULL, FK → `project.id` | 참여한 표준 프로젝트 |
| `start_date` | 개인 참여 시작일 | `date` | NULL | 일자까지 확인된 시작일 |
| `end_date` | 개인 참여 종료일 | `date` | NULL | 일자까지 확인된 종료일(월만 있으면 NULL) |
| `start_month` | 참여 시작월 | `char(7)` | NULL | `YYYY-MM` (월 정밀도 보존) |
| `end_month` | 참여 종료월 | `char(7)` | NULL | `YYYY-MM` (월 정밀도 보존) |
| `is_ongoing` | 현재 진행 중 여부 | `boolean` | NOT NULL, 기본 `false` | 현재 참여 중인 프로젝트면 `true` |
| `relation_type` | 참여 근거 유형 | `varchar(20)` | NOT NULL, CHECK | `DIRECT` \| `COLLABORATION` \| `MENTION` \| `INFERRED` |
| `achievement` | 주요 성과 | `text` | NULL | 프로젝트에서 낸 성과 문장(모달 표시) |
| `source_row_id` | 원문 행 ID | `text` | NOT NULL, FK → `source_row.id` | 출처 원문 행 |
| `decision_id` | 판정 근거 ID | `text` | NOT NULL, FK → `decision_log.id` | 프로젝트 정규화 판정 |
| `source_file_id` | 출처 파일 ID | `text` | NULL, FK → `profile_file.id` | 출처 프로필 파일 |
| `is_active` | 활성 여부 | `boolean` | NOT NULL, 기본 `true` | 하위 역할·기술의 활성 기준(조회 시 `true` 필수) |

---

### 32. `participation_role` (프로젝트 참여 시 역할)
직원이 특정 프로젝트 참여(`participation`)에서 수행한 역할(`role`)을 저장합니다. 활성 여부는 부모 `participation.is_active`를 상속받습니다.

| 컬럼명 | 한국어명 | 타입 | 키/제약 | 설명 |
| :--- | :--- | :--- | :--- | :--- |
| `id` | 참여 역할 ID | `text` | PK | 레코드 식별자 |
| `participation_id` | 참여 이력 ID | `text` | NOT NULL, UNIQUE(조합), FK → `participation.id` | 부모 프로젝트 참여 이력 |
| `role_id` | 역할 ID | `text` | NOT NULL, UNIQUE(조합), FK → `role.id` | 수행한 표준 역할(`R01~`) |
| `relation_type` | 근거 유형 | `varchar(20)` | NOT NULL, 기본 `DIRECT`, CHECK | `DIRECT` \| `COLLABORATION` \| `MENTION` \| `INFERRED` |
| `decision_id` | 판정 근거 ID | `text` | NULL, FK → `decision_log.id` | 역할 정규화 판정 |

---

### 33. `participation_skill` (프로젝트 참여 시 개인 수행 기술)
직원이 해당 프로젝트에서 **실제로 직접 사용한 기술**을 저장합니다. Neo4j `:APPLIED_SKILL`로 투영되며, `employee_skill`과 합쳐서 "해당 기술을 써 본 사람" 검색에 쓰입니다.

| 컬럼명 | 한국어명 | 타입 | 키/제약 | 설명 |
| :--- | :--- | :--- | :--- | :--- |
| `id` | 참여 기술 ID | `text` | PK | 레코드 식별자 |
| `participation_id` | 참여 이력 ID | `text` | NOT NULL, UNIQUE(조합), FK → `participation.id` | 부모 프로젝트 참여 이력 |
| `skill_id` | 표준 기술 ID | `text` | NOT NULL, UNIQUE(조합), FK → `skill.id` | 실제 사용한 기술(`S001~`) |
| `relation_type` | 근거 유형 | `varchar(20)` | NOT NULL, CHECK | `DIRECT` \| `COLLABORATION` \| `MENTION` \| `INFERRED` |
| `evidence_text` | 근거 발췌 문장 | `text` | NULL | 챗봇 모달에 보여줄 기술 사용 근거 텍스트 |
| `confidence` | 추출 신뢰도 | `numeric(5,4)` | NULL | AI 추출/판정 확신도 |
| `decision_id` | 판정 근거 ID | `text` | NULL, FK → `decision_log.id` | 기술 정규화 판정 |

---

### 34. `employee_skill` (직원 보유기술)
직원 프로필의 "보유기술" 목록과 현재 숙련도(`HIGH`/`MEDIUM`/`LOW`)를 저장합니다. 직원·기술별 최신값 1건씩 유지하며 Neo4j `:HAS_SKILL`로 투영됩니다.

| 컬럼명 | 한국어명 | 타입 | 키/제약 | 설명 |
| :--- | :--- | :--- | :--- | :--- |
| `employee_id` | 구성원 ID | `text` | PK, FK → `employee.id` | 대상 직원 |
| `member_skill_id` | 보유기술 카탈로그 ID | `text` | PK, FK → `member_skill_catalog.id` | 정규화된 보유기술(`MS001~MS162`) |
| `proficiency` | 숙련도 | `varchar(20)` | NULL, CHECK | `HIGH`(상) \| `MEDIUM`(중) \| `LOW`(하) |
| `evidence` | 근거 JSON | `jsonb` | NOT NULL | 원문 행·표기 등 근거 데이터 |
| `decision_id` | 판정 근거 ID | `text` | NULL, FK → `decision_log.id` | 보유기술 정규화 판정 |
| `source_file_id` | 출처 파일 ID | `text` | NULL, FK → `profile_file.id` | 출처 프로필 파일 |
| `is_active` | 활성 여부 | `boolean` | NOT NULL, 기본 `true` | 재업로드 대체 시 비활성화 |

---

### 35. `core_competency` (핵심역량 문장)
직원이 프로필에 작성한 핵심역량 요약 문장을 저장합니다. 그래프 노드로는 만들지 않고 챗봇 모달·직원 상세 화면에 표시합니다.

| 컬럼명 | 한국어명 | 타입 | 키/제약 | 설명 |
| :--- | :--- | :--- | :--- | :--- |
| `id` | 핵심역량 ID | `text` | PK | 항목 식별자 |
| `employee_id` | 구성원 ID | `text` | NOT NULL, FK → `employee.id` | 대상 직원 |
| `sentence` | 핵심역량 문장 | `text` | NOT NULL | 전처리된 핵심역량 설명 문장 |
| `source_row_id` | 원문 행 ID | `text` | NULL, FK → `source_row.id` | 출처 원문 행 |
| `source_file_id` | 출처 파일 ID | `text` | NULL, FK → `profile_file.id` | 출처 프로필 파일 |
| `is_active` | 활성 여부 | `boolean` | NOT NULL, 기본 `true` | 재업로드 대체 시 비활성화 |

---

### 36. `employee_certification` (직원 보유 자격증)
직원이 취득한 자격증과 취득일을 저장합니다. Neo4j `:HAS_CERTIFICATION` 관계로 투영됩니다.

| 컬럼명 | 한국어명 | 타입 | 키/제약 | 설명 |
| :--- | :--- | :--- | :--- | :--- |
| `id` | 보유 자격증 ID | `text` | PK | 레코드 식별자 |
| `employee_id` | 구성원 ID | `text` | NOT NULL, UNIQUE(조합), FK → `employee.id` | 대상 직원 |
| `certification_id` | 자격증 마스터 ID | `text` | NOT NULL, UNIQUE(조합), FK → `certification_master.id` | 정규화된 자격증(`CE001~`) |
| `acquired_date` | 취득일 | `date` | NULL, UNIQUE(조합) | 자격증 취득 날짜(NULL 포함 중복 방지) |
| `decision_id` | 판정 근거 ID | `text` | NULL, FK → `decision_log.id` | 자격증 정규화 판정 |
| `source_file_id` | 출처 파일 ID | `text` | NULL, FK → `profile_file.id` | 출처 프로필 파일 |
| `is_active` | 활성 여부 | `boolean` | NOT NULL, 기본 `true` | 재업로드 대체 시 비활성화 |

---

### 37. `expert_activity` (전문가 활동 이력)
사내/대외 강의, 기술자문 등 직원의 전문가 대외 활동 이력을 저장합니다. 그래프 노드는 만들지 않고 상세 모달에 표시합니다.

| 컬럼명 | 한국어명 | 타입 | 키/제약 | 설명 |
| :--- | :--- | :--- | :--- | :--- |
| `id` | 활동 ID | `text` | PK | 활동 이력 식별자 |
| `employee_id` | 구성원 ID | `text` | NOT NULL, FK → `employee.id` | 대상 직원 |
| `title` | 활동명 | `text` | NOT NULL | 강의·자문 제목 |
| `scope` | 활동 구분 | `varchar(20)` | NULL, CHECK | `사내` \| `대외` |
| `activity_type` | 활동 유형 | `varchar(30)` | NULL, CHECK | `강의` \| `기술자문` \| `기타` |
| `start_date` | 시작일 | `date` | NULL | 활동 시작 날짜 |
| `end_date` | 종료일 | `date` | NULL | 활동 종료 날짜 |
| `description` | 상세 설명 | `text` | NULL | 활동 내용 요약 |
| `source_row_id` | 원문 행 ID | `text` | NULL, FK → `source_row.id` | 출처 원문 행 |
| `source_file_id` | 출처 파일 ID | `text` | NULL, FK → `profile_file.id` | 출처 프로필 파일 |
| `is_active` | 활성 여부 | `boolean` | NOT NULL, 기본 `true` | 재업로드 대체 시 비활성화 |

---

### 38. `award` (수상 이력)
직원의 사내·외 수상 경력을 저장합니다. 그래프 노드는 만들지 않고 상세 모달에 표시합니다.

| 컬럼명 | 한국어명 | 타입 | 키/제약 | 설명 |
| :--- | :--- | :--- | :--- | :--- |
| `id` | 수상 ID | `text` | PK | 수상 이력 식별자 |
| `employee_id` | 구성원 ID | `text` | NOT NULL, FK → `employee.id` | 대상 직원 |
| `title` | 수상명 | `text` | NOT NULL | 상장·포상 명칭 |
| `award_date` | 수상일 | `date` | NULL | 수상 날짜 |
| `awarded_by` | 수여 기관 | `text` | NULL | 상을 준 기관·회사 |
| `reason` | 수상 사유 | `text` | NULL | 공적·수상 이유 |
| `source_row_id` | 원문 행 ID | `text` | NULL, FK → `source_row.id` | 출처 원문 행 |
| `source_file_id` | 출처 파일 ID | `text` | NULL, FK → `profile_file.id` | 출처 프로필 파일 |
| `is_active` | 활성 여부 | `boolean` | NOT NULL, 기본 `true` | 재업로드 대체 시 비활성화 |
