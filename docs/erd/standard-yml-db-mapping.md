# `standard.yml` ↔ DB 컬럼·ID 대조표 및 수정 항목 (v3.0 최신본 기준)

- **작성일:** 2026-11-23 (ERD v3 반영 완료 기준 갱신)
- **대조 원본:**
  - **최신 `standard.yml` (v3.0):** Google Drive 공유본 (`standard.yml`, 1,160,988 bytes, **14개 최상위 섹션**, Confluence `데이터 정리(v 3.0)` 기준, 전수 파싱 검증)
  - **DB 주 대조 대상:** [jevra-erd-v3.dbml](file:///Users/gimhyeongju/Desktop/FinalProj/code/JevRa-Server/docs/erd/jevra-erd-v3.dbml) (**2026-11-23 v3.0 반영본** — 43개 테이블, 78개 FK 관계 검증 완료)
  - **참고 대조:** `code/JevRa-Server/src/main/resources/schema.sql` (현재 배포 DDL은 인증 3개 테이블 `users`, `refresh_tokens`, `email_verifications`만 존재), `4vanna/JevRA-AI` (`develop`) `config/standard.yml` (JEV-85 병합 후 Drive 대조 사본과 동일 — 5장 참고)

---

## 1. 핵심 수정 항목 및 반영 현황 (우선순위별)

> 범례: **`[ERD 반영 완료]`** `jevra-erd-v3.dbml`에 반영 완료 / **`[로더 매핑 필수 · P0]`** Seed 로더·DDL 작성 시 반드시 지켜야 하는 변환/제약 / **`[합의 필요 · P2]`** 기본값·레포 동기화·오타 보정 필요 / **`[적재 제외]`** 가상 프로필 생성용 설계값

| 상태 | 대상 (`standard.yml` ↔ DB v3) | 발견된 불일치 (실데이터 검증) | 반영 내용 / 조치 방향 |
| :--- | :--- | :--- | :--- |
| **`[ERD 반영 완료]`** | `skill` + `member_skill` ↔ `skill.category` | `standard.yml`의 `skill`(530건)에 `category` 필드가 없고, `member_skill`(162행, 고유 158건)과 `skill.skill`의 정확 일치는 34건뿐이며 `MySQL`·`Oracle`·`JavaScript`·`Java` 4개는 2개 카테고리에 중복 매핑 | `jevra-erd-v3.dbml`에서 **`skill.category` 제거** 완료. 보유기술 분류는 `tech_category`, `tech_category_skillset`, `member_skill_catalog` 3개 테이블로 분리 완료 |
| **`[ERD 반영 완료]`** | `project_client` ↔ `project_client.relationship_kind` | `standard.yml`의 `project_client`(2,570건)에는 `(project_id, client_id)`만 존재하고 `relationship_kind`가 없음 (최종 고객 연결) | `jevra-erd-v3.dbml`의 `project_client.relationship_kind`에 **`default: 'FINAL_CUSTOMER'`** 추가 완료 (Seed 적재 시 기본값 사용) |
| **`[ERD 반영 완료]`** | `team.from_year` / `to_year` ↔ `team` 운영 연도 | YAML은 연도 정수(`1999` 등, `to_year` null 82/214건), 기존 ERD는 `active_from`/`active_to` (`date`) | `jevra-erd-v3.dbml`의 `team` 컬럼을 **`from_year smallint`, `to_year smallint`**로 변경 완료 |
| **`[ERD 반영 완료]`** | `tech_category (TC01~TC55)` & `member_skill (162건)` | 기존 ERD에 독립 테이블 부재 | `jevra-erd-v3.dbml` ZONE 2에 **`tech_category`**, **`tech_category_skillset`**, **`member_skill_catalog`** 테이블 및 FK 3건 추가 완료 |
| **`[로더 매핑 필수 · P0]`** | `project.start_date` / `end_date` ↔ `project.contract_start_month` / `contract_end_month` | **필드명 불일치** (값은 2,570건 모두 `YYYY-MM` `char(7)` 형식, `end_date` null 40건, `end < start` 0건) | ERD 주석에 매핑 명시 완료. Seed 로더에서 `start_date→contract_start_month`, `end_date→contract_end_month` 변환 필수 |
| **`[로더 매핑 필수 · P0]`** | 8개 마스터의 명칭 필드명 ↔ DB `*.name` | `certification`만 `name`을 쓰고, `client`·`domain`·`skill`·`role`·`job`·`job_grade`·`skillset`·`team` 8개 섹션은 **섹션명을 필드명으로 사용** (`client.client`, `skill.skill` 등) | ERD 주석에 매핑 명시 완료. Seed 로더에서 8개 섹션의 `<section> → name` 변환 매핑 고정 |
| **`[로더 매핑 필수 · P0]`** | `skillset.id (SS01~SS25)` ID 정규식 & `project.name` | `standard.yml`은 **2자리(`SS01~SS25`)** (`^SS[0-9]{3,}$` 적용 시 25건 전량 실패). `project.name`은 동명 프로젝트 **35건** 존재 | ERD 주석에 `^SS[0-9]{2,}$` 및 `UNIQUE` 금지 명시 완료. PostgreSQL DDL 작성 시 동일 적용 필수 |
| **`[로더 매핑 필수 · P1]`** | `job_grade (G1~G5)` ↔ `job_grade.sort_order` (`NOT NULL`) | `standard.yml`의 `job_grade`에는 `id`, `job_grade`만 있고 `sort_order`가 없음 | ERD 주석에 파생 규칙 명시 완료. Seed 로더에서 `G1→1 … G5→5` 자동 파생 |
| **`[합의 필요 · P2]`** | `skill.vendor_skill_id` / `owner_client_id` / `korean_names` | DB v3 `skill` 테이블에 존재하나 최신 `standard.yml`에는 없는 보강 컬럼 | Seed 적재 시 `vendor_skill_id=null`, `owner_client_id=null`, `korean_names='[]'` 기본값 유지 확인 |
| **`[합의 필요 · P2]`** | `member_skill` 오타 | `"Batch Architectue 수립"`에 `r` 누락 | 표준 데이터 담당자에게 정정 요청 |

---

## 2. ID 형식 전수 대조표 (`standard.yml` 14개 최상위 섹션)

구글 드라이브 최신 `standard.yml`(v3.0) 전수 파싱 결과입니다. 모든 ID 보유 섹션에서 **ID 중복 0건**, **FK 깨짐 0건**을 확인했습니다.

| # | `standard.yml` 섹션 | 건수 | 실제 ID 형식 (최소~최대) | 권장 CHECK 정규식 | DB v3 대상 테이블 | 상태 / 적재 메모 |
| :-: | :--- | ---: | :--- | :--- | :--- | :--- |
| 1 | `client` | 80 | `C01` ~ `C80` (3자) | `^C[0-9]{2,}$` | `client` | **`[로더 · P0]`** 필드명 `client → name` |
| 2 | `project` | 2,570 | `P0001` ~ `P2570` (5자) | `^P[0-9]{4,}$` | `project` | **`[로더 · P0]`** `start_date`/`end_date` 매핑 · `name` 중복 **35건**(`UNIQUE` 금지) |
| 3 | `project_domain` | 2,570 | 복합키 `(project_id, domain_id)` | — | `project_domain` | **일치** (`decision_id=null`, 프로젝트당 1건) |
| 4 | `project_client` | 2,570 | 복합키 `(project_id, client_id)` | — | `project_client` | **`[ERD 반영 완료]`** `relationship_kind` 기본값 `'FINAL_CUSTOMER'` 추가 |
| 5 | `domain` | 10 | `D01` ~ `D10` (3자) | `^D[0-9]{2,}$` | `domain` | **`[로더 · P0]`** 필드명 `domain → name` (`D10 Global`은 프로젝트 0건) |
| 6 | `skill` | 530 | `S001` ~ `S530` (4자) | `^S[0-9]{3,}$` | `skill` | **`[ERD 반영 완료]`** `category` 제거 · **`[로더 · P0]`** `skill → name` |
| 7 | `role` | 23 | `R01` ~ `R23` (3자) | `^R[0-9]{2,}$` | `role` | **`[로더 · P0]`** 필드명 `role → name` |
| 8 | `job` | 8 | `J01` ~ `J08` (3자) | `^J[0-9]{2,}$` | `job` | **`[로더 · P0]`** `job → name` (`job_definition`은 **일치**) |
| 9 | `job_grade` | 5 | `G1` ~ `G5` (2자) | `^G[1-5]$` | `job_grade` | **`[로더 · P0/P1]`** `job_grade → name` + `sort_order` 파생 |
| 10 | `skillset` | 25 | `SS01` ~ `SS25` (4자) | `^SS[0-9]{2,}$` | `skillset` | **`[로더 · P0]`** `skillset → name` + 2자리 ID 허용 (`skillset_scope`는 **일치**) |
| 11 | `team` | 214 | `T001` ~ `T214` (4자) | `^T[0-9]{3,}$` | `team` | **`[ERD 반영 완료]`** `from_year/to_year` 변경 · **`[로더 · P0]`** `team → name` |
| 12 | `tech_category` | 55 | `TC01` ~ `TC55` (4자) | `^TC[0-9]{2,}$` | `tech_category`, `tech_category_skillset` | **`[ERD 반영 완료]`** 테이블·FK 신설 (로더에서 `skillsets` 문자열→`skillset_id` 역조회) |
| 13 | `member_skill` | 162 | ID 없음 (`skill`, `category`) | — | `member_skill_catalog` | **`[ERD 반영 완료]`** 복합 PK `(skill_name, tech_category_id)` 신설 (로더에서 `category`→`tech_category_id` 역조회) |
| 14 | `certification` | 103 | `CE001` ~ `CE103` (5자) | `^CE[0-9]{3,}$` | `certification_master` | **필드 완전 일치** (테이블명만 `certification` ↔ `certification_master`) |

---

## 3. 섹션별 · 필드별 상세 대조표 (`standard.yml` v3.0 ↔ `jevra-erd-v3.dbml`)

### 3.1 `client` (80건) ↔ `client`

| `standard.yml` 필드 | 실측 타입 / null 건수 / 최대 길이 | `jevra-erd-v3.dbml` 컬럼 | DB 타입 / 제약 | 판정 | 수정·적재 메모 |
| :--- | :--- | :--- | :--- | :---: | :--- |
| `id` | `String` / 0 null / 3자 | `client.id` | `text [pk]` | 일치 | `C01~C80` (중복 0) |
| `client` | `String` / 0 null / 고유 80 | `client.name` | `text [not null]` | **`[로더 · P0]`** | **필드명 매핑** (`client` → `name`) |
| `legal_name` | `String\|null` / 43 null | `client.legal_name` | `text [null]` | 일치 | 공공기관 등 null 정상 |
| `english_abbreviation` | `String\|null` / 62 null | `client.english_abbreviation` | `text [null]` | 일치 | 예: `SK`, `SKT`, `SKB` |
| `group_name` | `String\|null` / 54 null | `client.group_name` | `text [null]` | 일치 | 고유 12개 그룹 (`SK그룹`, `네이버`, `카카오` 등) |

---

### 3.2 `project` (2,570건) ↔ `project`

| `standard.yml` 필드 | 실측 타입 / null 건수 / 최대 길이 | `jevra-erd-v3.dbml` 컬럼 | DB 타입 / 제약 | 판정 | 수정·적재 메모 |
| :--- | :--- | :--- | :--- | :---: | :--- |
| `id` | `String` / 0 null / 5자 | `project.id` | `text [pk]` | 일치 | `P0001~P2570` (중복 0) |
| `name` | `String` / 0 null / 고유 2,535 | `project.name` | `text [not null]` | 일치 | **중복 35건 존재** → `UNIQUE(name)` 제약 금지 (ERD 주석 반영) |
| `program_key` | `String` / 0 null / 고유 1,114 | `project.program_key` | `text [null]` | 일치 | 예: `C01_PG01` |
| `business_type` | `String` / 0 null / 3종 | `project.business_type` | `text [not null]` | 일치 | 실측: `구축`(1,124), `운영`(910), `고도화`(536) |
| `stage` | `String\|null` / 1,905 null | `project.stage` | `text [null]` | 일치 | 실측: `1차`(218), `2차`(256), `3차`(171), `4차`(10), `5차`(10) |
| `project_year` | `Integer` / 0 null / 4자리 | `project.project_year` | `int [not null]` | 일치 | 2,570건 전수 `start_date[:4]`와 일치 확인 |
| `start_date` | `String` `YYYY-MM` / 0 null / 7자 | `project.contract_start_month` | `char(7) [not null]` | **`[로더 · P0]`** | **필드명 매핑** (`start_date` → `contract_start_month`) |
| `end_date` | `String\|null` `YYYY-MM` / 40 null / 7자 | `project.contract_end_month` | `char(7) [null]` | **`[로더 · P0]`** | **필드명 매핑** (`end_date` → `contract_end_month`). `end < start` 0건 |
| `is_internal` | `Boolean` / 0 null | `project.is_internal` | `boolean [not null, default: false]` | 일치 | 실측: `false`(2,554), `true`(16) |
| `skill_ids` | `Array<String>` / 0 null / 최대 32개 | *(적재 금지)* | — | **`[적재 제외]`** | 가상 프로필 생성용 설계값. `project_skill`에 복사 금지 (원문 근거 확정 후 적재). 단, 참조 `S001~S530` 무결성은 100% 유효 |

---

### 3.3 `project_domain` (2,570건) & `project_client` (2,570건)

공식 관계는 출처별로 저장한다. Seed 적재기는 `source=SEED`를 지정하며 `decision_id`와 `source_file_id`는 NULL이다. 행의 PK는 자동 발급한 `id`이고 같은 표준 관계의 Seed 중복은 고유 인덱스로 막는다.


| `standard.yml` 필드 | 실측 타입 / null 건수 | `jevra-erd-v3.dbml` 컬럼 | DB 타입 / 제약 | 판정 | 수정·적재 메모 |
| :--- | :--- | :--- | :--- | :---: | :--- |
| `project_domain.project_id` | `String` / 0 null / 고유 2,570 | `project_domain.project_id` | `text [not null]` | 일치 | `project.id` 누락/초과 0건 |
| `project_domain.domain_id` | `String` / 0 null / 9종 사용 | `project_domain.domain_id` | `text [not null]` | 일치 | `domain.id` 무결성 100% (`D10 Global`만 0건) |
| *(없음)* | — | `project_domain.decision_id` | `text [null]` | 일치 | Seed 적재 시 `null` |
| `project_client.project_id` | `String` / 0 null / 고유 2,570 | `project_client.project_id` | `text [not null]` | 일치 | `project.id` 누락/초과 0건 |
| `project_client.client_id` | `String` / 0 null / 80종 사용 | `project_client.client_id` | `text [not null]` | 일치 | `client.id` 무결성 100% |
| *(없음)* | — | `project_client.relationship_kind` | `text [not null, default: 'FINAL_CUSTOMER']` | **`[ERD 반영 완료]`** | YAML에 컬럼 없음(최종 고객 연결). ERD 기본값 `'FINAL_CUSTOMER'` 추가 완료 |
| *(없음)* | — | `project_client.decision_id` | `text [null]` | 일치 | Seed 적재 시 `null` |

---

### 3.4 `domain` (10건) · `role` (23건)

| `standard.yml` 필드 | 실측 타입 / null 건수 / 최대 길이 | `jevra-erd-v3.dbml` 컬럼 | DB 타입 / 제약 | 판정 | 수정·적재 메모 |
| :--- | :--- | :--- | :--- | :---: | :--- |
| `domain.id` | `String` / 0 null / 3자 | `domain.id` | `text [pk]` | 일치 | `D01~D10` |
| `domain.domain` | `String` / 0 null / 13자 | `domain.name` | `text [not null, unique]` | **`[로더 · P0]`** | **필드명 매핑** (`domain` → `name`), 중복 0건 |
| `role.id` | `String` / 0 null / 3자 | `role.id` | `text [pk]` | 일치 | `R01~R23` |
| `role.role` | `String` / 0 null / 11자 | `role.name` | `text [not null, unique]` | **`[로더 · P0]`** | **필드명 매핑** (`role` → `name`), 중복 0건 |

---

### 3.5 `skill` (530건) · `tech_category` (55건) · `member_skill` (162건)

| `standard.yml` 필드 | 실측 타입 / null 건수 / 최대 길이 | `jevra-erd-v3.dbml` 컬럼 | DB 타입 / 제약 | 판정 | 수정·적재 메모 |
| :--- | :--- | :--- | :--- | :---: | :--- |
| `skill.id` | `String` / 0 null / 4자 | `skill.id` | `text [pk]` | 일치 | `S001~S530` |
| `skill.skill` | `String` / 0 null / 32자 | `skill.name` | `text [not null]` | **`[로더 · P0]`** | **필드명 매핑** (`skill` → `name`), 중복 0건 |
| `skill.kind` | `String` / 0 null / 15종 | `skill.kind` | `text [not null]` | 일치 | `프로그래밍 언어`, `클라우드`, `AI·머신러닝` 등 15종 (`skill.category`는 ERD에서 제거 완료) |
| *(없음)* | — | `skill.korean_names` | `jsonb [not null, default: '[]']` | **`[합의 필요 · P2]`** | Seed 적재 시 `'[]'` 기본값 유지 (JEV-76 별도 보강) |
| *(없음)* | — | `skill.vendor_skill_id` | `text [null]` | **`[합의 필요 · P2]`** | 최신 v3.0 YAML에 없음 → `null` 유지 |
| *(없음)* | — | `skill.owner_client_id` | `text [null]` | **`[합의 필요 · P2]`** | 최신 v3.0 YAML에 없음 → `null` 유지 |
| `tech_category.id` | `String` / 0 null / 4자 | `tech_category.id` | `text [pk]` | **`[ERD 반영 완료]`** | `TC01~TC55` |
| `tech_category.category` | `String` / 0 null / 35자 | `tech_category.category` | `text [not null, unique]` | **`[ERD 반영 완료]`** | 중복 0건 (`AA_Design` 등 55개) |
| `tech_category.skillsets` | `Array<String>` / 0 null / 최대 5개 | `tech_category_skillset.skillset_id` | `text [pk, fk → skillset.id]` | **`[ERD 반영 완료]`** | YAML 문자열(`skillset.skillset`, 25/25 일치) → Seed 로더에서 `skillset_id`로 역조회 적재 |
| `member_skill.skill` | `String` / 0 null / 고유 158 | `member_skill_catalog.skill_name` | `text [pk]` | **`[ERD 반영 완료]`** | 기술명+업무역량 혼재 (`"Batch Architectue 수립"` 오타 포함). 4개 기술 복수 카테고리 수용 |
| `member_skill.category` | `String` / 0 null / 55종 | `member_skill_catalog.tech_category_id` | `text [pk, fk → tech_category.id]` | **`[ERD 반영 완료]`** | YAML 문자열(`tech_category.category`, 55/55 일치) → Seed 로더에서 `tech_category_id`로 역조회 적재 |

> **실데이터 검증 참고 (`member_skill` 복수 카테고리 4건):**
> - `MySQL` → `DB운영_RDB`, `백엔드 개발_데이터베이스`
> - `Oracle` → `DB운영_RDB`, `백엔드 개발_데이터베이스`
> - `JavaScript` → `UX/UI_구현`, `프론트엔드 개발_웹 프로그래밍 언어`
> - `Java` → `백엔드 개발_프로그래밍 언어`, `프론트엔드 개발_웹 프로그래밍 언어`
>
> 위 구조에 맞춰 `skill.category`를 제거하고 `member_skill_catalog(skill_name, tech_category_id)` 복합 PK 테이블로 분리했습니다.

---

### 3.6 `job` (8건) · `job_grade` (5건) · `skillset` (25건)

| `standard.yml` 필드 | 실측 타입 / null 건수 / 최대 길이 | `jevra-erd-v3.dbml` 컬럼 | DB 타입 / 제약 | 판정 | 수정·적재 메모 |
| :--- | :--- | :--- | :--- | :---: | :--- |
| `job.id` | `String` / 0 null / 3자 | `job.id` | `text [pk]` | 일치 | `J01~J08` |
| `job.job` | `String` / 0 null / 23자 | `job.name` | `text [not null, unique]` | **`[로더 · P0]`** | **필드명 매핑** (`job` → `name`) |
| `job.job_definition` | `String` / 0 null / 78자 | `job.job_definition` | `text [null]` | **일치** | 최신 v3.0 YAML과 ERD v3 컬럼명 정확히 일치 |
| `job_grade.id` | `String` / 0 null / 2자 | `job_grade.id` | `text [pk]` | 일치 | `G1~G5` |
| `job_grade.job_grade` | `String` / 0 null / 10자 | `job_grade.name` | `text [not null, unique]` | **`[로더 · P0]`** | **필드명 매핑** (`job_grade` → `name`: Associate~Master) |
| *(없음)* | — | `job_grade.sort_order` | `int [not null]` | **`[로더 · P1]`** | YAML에 없음 → `G1→1 … G5→5` 자동 파생 필수 |
| `skillset.id` | `String` / 0 null / 4자 | `skillset.id` | `text [pk]` | **`[DDL · P0]`** | `SS01~SS25` (**2자리 숫자**, DDL CHECK `^SS[0-9]{2,}$` 필수, ERD 주석 반영) |
| `skillset.skillset` | `String` / 0 null / 31자 | `skillset.name` | `text [not null]` | **`[로더 · P0]`** | **필드명 매핑** (`skillset` → `name`) |
| `skillset.job_id` | `String` / 0 null / 3자 | `skillset.job_id` | `text [not null]` | 일치 | `J01~J08` 전수 유효 |
| `skillset.skillset_scope` | `String` / 0 null / 108자 | `skillset.skillset_scope` | `text [null]` | **일치** | 최신 v3.0 YAML과 ERD v3 컬럼명 정확히 일치 |

---

### 3.7 `team` (214건) ↔ `team`

| `standard.yml` 필드 | 실측 타입 / null 건수 / 최대 길이 | `jevra-erd-v3.dbml` 컬럼 | DB 타입 / 제약 | 판정 | 수정·적재 메모 |
| :--- | :--- | :--- | :--- | :---: | :--- |
| `team.id` | `String` / 0 null / 4자 | `team.id` | `text [pk]` | 일치 | `T001~T214` |
| `team.team` | `String` / 0 null / 30자 | `team.name` | `text [not null]` | **`[로더 · P0]`** | **필드명 매핑** (`team` → `name`), 중복 0건 |
| `team.from_year` | `Integer` / 0 null (1999~2026) | `team.from_year` | `smallint [null]` | **`[ERD 반영 완료]`** | 기존 `active_from date` → `from_year smallint` 변경 완료 |
| `team.to_year` | `Integer\|null` / 82 null | `team.to_year` | `smallint [null]` | **`[ERD 반영 완료]`** | 기존 `active_to date` → `to_year smallint` 변경 완료 (`null`=운영 중) |
| *(없음)* | — | `team.parent_team_id` / `leader_employee_id` | `text [null]` | 일치 | 운영 조직도·팀장 매핑용 확장 컬럼 (Seed 시 `null`) |

---

### 3.8 `certification` (103건) ↔ `certification_master`

| `standard.yml` 필드 | 실측 타입 / null 건수 / 최대 길이 | `jevra-erd-v3.dbml` 컬럼 | DB 타입 / 제약 | 판정 | 수정·적재 메모 |
| :--- | :--- | :--- | :--- | :---: | :--- |
| `certification.id` | `String` / 0 null / 5자 | `certification_master.id` | `text [pk]` | 일치 | `CE001~CE103` (테이블명만 `certification_master`) |
| `certification.name` | `String` / 0 null / 51자 | `certification_master.name` | `text [not null]` | **일치** | 유일하게 YAML에서도 `name` 사용, 중복 0건 |
| `certification.cert_type` | `String` / 0 null / 4종 | `certification_master.cert_type` | `text [not null]` | **일치** | 실측: `Vendor인증`(53), `국가인증`(27), `국제인증`(16), `기타`(7) — ERD 주석 4종과 100% 일치 |
| `certification.issuer` | `String` / 0 null / 고유 40 | `certification_master.issuer` | `text [not null]` | **일치** | 40개 발급기관 문자열 (`한국데이터산업진흥원` 등) |

---

## 4. 반영 완료 내역 및 남은 작업 체크리스트

### 4.1 `jevra-erd-v3.dbml` 반영 완료
- [x] `skill.category` 컬럼 제거 (`skill`은 `id, name, kind, korean_names, vendor_skill_id, owner_client_id` 유지)
- [x] `tech_category`, `tech_category_skillset`, `member_skill_catalog` 3개 테이블 및 FK 3건 추가
- [x] `project_client.relationship_kind`에 `default: 'FINAL_CUSTOMER'` 추가
- [x] `team.active_from`/`active_to` (`date`) → `team.from_year`/`to_year` (`smallint`) 변경
- [x] `skillset.id` (`^SS[0-9]{2,}$`), `project.name` (`UNIQUE` 금지), `job_grade.sort_order` 파생, `start_date`/`end_date` 매핑 주석 명시

### 4.2 Seed 로더 · DDL · 데이터 동기화 남은 작업
- [ ] **[P0 · Seed 로더]** 10개 필드명 변환 매핑 구현:
  - `client.client → name`, `domain.domain → name`, `skill.skill → name`, `role.role → name`, `job.job → name`, `job_grade.job_grade → name`, `skillset.skillset → name`, `team.team → name`
  - `project.start_date → contract_start_month`, `project.end_date → contract_end_month`
- [ ] **[P0 · Seed 로더]** 문자열 역조회 매핑 구현:
  - `tech_category.skillsets[]` (`skillset.name` → `skillset.id`) → `tech_category_skillset`
  - `member_skill.category` (`tech_category.category` → `tech_category.id`) → `member_skill_catalog`
- [ ] **[P0 · PostgreSQL DDL]** `skillset.id` CHECK 제약은 반드시 `^SS[0-9]{2,}$` 허용, `project.name`에는 `UNIQUE` 제약 금지
- [ ] **[P1 · Seed 로더]** `job_grade.sort_order`는 `id` 숫자(`G1→1 … G5→5`)에서 자동 추출
- [ ] **[P2 · 데이터 보정]** `standard.yml`의 `member_skill` 오타 `"Batch Architectue 수립"` → `"Batch Architecture 수립"` 수정 요청
- [x] GitHub AI `develop`의 YAML과 대조에 사용한 Drive 사본의 SHA-256 일치 확인 (5장).

---

## 5. GitHub 원본 검증 (2026-11-23)

AI 저장소의 기본 브랜치 `develop`에서 [JEV-85 PR #64](https://github.com/4vanna/JevRA-AI/pull/64)가 11월 23일 11:19 KST에 병합됐다. 확인한 [standard.yml](https://github.com/4vanna/JevRA-AI/blob/ef30409b969cc01e66c0b4cd93b11daf77edc4f0/config/standard.yml)은 대조에 사용한 Drive 사본과 크기(1,160,988바이트) 및 SHA-256(`bae49e1c8cd0c283600f61af9602eed95bc707ad21b60134b0ecfbf16376eab4`)이 같다. 두 파일 모두 최상위 섹션이 14개다.

자격증 발급기관은 자격명 판정 결과로 선택한 표준 자격증의 `issuer`에서 가져온다. AI는 독립적인 `CERT_ISSUER` 판정을 생성하지 않는다. 숙련도·자격 구분·활동 범위·활동 유형은 텍스트로 전달하므로 BE 전처리 명세에서 `proficiency_id`, `cert_type_id`, `scope_id`, `activity_type_id`를 필수로 요구하면 v3.0 출력과 충돌한다.
