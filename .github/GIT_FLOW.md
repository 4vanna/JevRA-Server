# Git 및 이슈 관리 컨벤션

## 1. 브랜치 전략 (간소화 Git Flow)

`main`과 `develop`을 장기 브랜치로 사용합니다.

```
feat/JEV-12-graph-api ─┐
fix/JEV-15-parser-bug ─┼─▶ develop ──(배포/발표 시점)──▶ main
docs/JEV-5-readme ─────┘
```

| 브랜치 | 시작점 | 병합 대상 | 역할 |
|---|---|---|---|
| `main` | - | - | 배포/발표 가능한 안정 버전 (`develop`에서만 머지) |
| `develop` | `main` | `main` | 기본 통합 브랜치. 모든 작업 브랜치는 여기서 만들고 여기로 머지 |
| `<type>/JEV-<번호>-<short-name>` | `develop` | `develop` | 이슈 1개당 작업 브랜치 1개 (`feat`, `fix`, `chore`, `docs`, `refactor` 등). **이슈 생성 시 자동 생성** |
| `hotfix/JEV-<번호>-<short-name>` | `main` | `main`, `develop` | 운영 긴급 수정 |

### 금지 사항
- `main`, `develop`에 직접 push 하지 않는다. 반드시 PR로 머지한다.
- `main`, `develop`을 삭제하거나 force push 하지 않는다.

---

## 2. 언제 GitHub Issue를 만드는가? (`1 PR = 1 Issue` 원칙)

코드를 작성하거나 문서를 수정해 PR을 올리기 전에는 **반드시 먼저 GitHub Issue를 발행**합니다.
Jira 티켓은 이슈를 만들면 **자동으로 생성**되므로 Jira에서 따로 만들지 않습니다.

| 상황 (언제 만드나?) | 사용하는 템플릿 | 라벨 | 이슈 제목 예시 (자동 생성 후) |
|---|---|---|---|
| **1. 초기 세팅 / 환경 구성 / 빌드·인프라 설정**<br/>• 프로젝트 초기 생성, `.gitignore`, Docker Compose(`PostgreSQL`, `Neo4j`)<br/>• 의존성 추가, CI/CD, 폴더 구조 변경 | **기타 작업 (`task.yml`)** | `chore` | `chore(server): Spring Boot 프로젝트 및 .gitignore 설정 (JEV-3)`<br/>`chore(infra): PostgreSQL·Neo4j Docker Compose 설정 (JEV-4)` |
| **2. 문서 추가 및 수정**<br/>• README 실행 방법, 컨벤션, API 명세, DB/그래프 스키마 문서 | **기타 작업 (`task.yml`)**<br/>*(제목 `docs`로 변경)* | `docs` | `docs(readme): 로컬 실행 및 환경 변수 가이드 추가 (JEV-5)` |
| **3. 새로운 기능 개발 (WBS / 요구사항 단위)**<br/>• 한 번에 리뷰 가능한 단위(API 1~2개, 화면 1개, 파이프라인 노드 1개)로 분리<br/>• 개요에 관련 `요구사항(FR-01 등)`, `선행/후속 이슈` 명시, `상위 에픽` 입력 | **기능 요청 (`feature.yml`)** | `feat`<br/>*(급하면 `priority: high`)* | `feat(graph): 인재 지식 그래프 노드·관계 조회 API 구현 (JEV-12)`<br/>`feat(parser): 마크다운 프로필 표 파서 및 꼬리표 필터 구현 (JEV-14)` |
| **4. 버그 수정 / 예외 처리 보완**<br/>• 의도와 다르게 동작하는 문제 발견 시 (`재현 방법 → 기대 동작 → 실제 동작` 기록) | **버그 리포트 (`bug.yml`)** | `fix` | `fix(parser): HTML 엔티티(c&#35;)가 C#으로 복원되지 않는 문제 (JEV-21)` |
| **5. 리팩터링 / UI 스타일 / 테스트 추가**<br/>• 동작 변화 없는 구조 개선(`refactor`), 화면 스타일 조정(`style`), 테스트 추가(`test`) | **기타 작업 (`task.yml`)**<br/>*(제목 타입 변경)* | `refactor`<br/>`style`<br/>`test` | `style(client): 그래프 사이드바 높이를 화면 크기에 맞게 조정 (JEV-25)`<br/>`test(agent): 확신도 3단계 분기 단위 테스트 추가 (JEV-26)` |

---

## 3. 작업 흐름 (Issue ➔ Branch ➔ Commit ➔ PR)

1. **이슈 발행**: GitHub에서 이슈 템플릿(`✨ 기능 요청` / `🐞 버그 리포트` / `🛠️ 기타 작업`)을 골라 이슈를 생성합니다.
   - 제목은 `<type>(<scope>): <subject>`로 쓰고, `이슈 유형`(`작업`/`스토리`), `상위 에픽`(선택), `레이블`, `브랜치명`(영문 short-name)을 입력합니다.
2. **자동 처리 (GitHub Actions `Jira - Create issue`)**: 이슈를 만들면 아래가 자동으로 실행됩니다.
   - Jira 티켓 생성 (선택한 이슈 유형 / 요약 `[BE] <subject>` / 상위 에픽·레이블 연결)
   - `develop`에서 `<type>/JEV-<번호>-<브랜치명>` 브랜치 생성
   - 이슈 제목 끝에 `(JEV-<번호>)` 추가, Jira 링크·브랜치·커밋 제목 예시를 댓글로 안내
   - 이미 Jira 티켓이 있다면 이슈 제목 끝에 `(JEV-<번호>)`를 직접 적으면 자동 생성을 건너뜁니다. 이때 브랜치는 직접 만듭니다.
3. **브랜치 받기**:
```bash
git fetch origin && git switch <type>/JEV-<jira번호>-<short-name>
```
4. **작업 및 커밋**:
   - 형식: `<type>(<scope>): <subject> (#<issue-number>, JEV-<jira-number>)`
   - 예: `feat(graph): 인재 지식 그래프 다중 홉 조회 API 추가 (#12, JEV-15)`
5. **PR 생성 (`develop` 대상)**:
   - PR 제목: `<type>(<scope>): <subject> (#<issue-number>, JEV-<jira-number>)`
   - PR 본문 상단에 `Closes #<issue-number>`와 `Jira: JEV-<jira-number>`를 포함합니다.
6. **머지 후 정리 (자동)**:
   - PR이 `develop`에 머지되면 GitHub 이슈(`#12`)가 자동으로 닫히고, Jira(`JEV-15`)가 **완료** 상태로 자동 전환됩니다 (GitHub Actions `Jira - Close issue`).
   - 이슈를 "Not planned"로 닫으면 Jira 상태는 바뀌지 않습니다.

> 자동화에는 저장소 Secrets `JIRA_EMAIL`, `JIRA_API_TOKEN`이 필요합니다.

---

## 4. 타입 및 라벨 목록

이슈와 PR에는 동일한 이름의 타입 라벨을 붙입니다.

| 타입 / 라벨 | 설명 |
|---|---|
| `feat` | 새로운 기능 추가 |
| `fix` | 버그 수정 |
| `docs` | 문서 작성 및 수정 |
| `chore` | 설정, 빌드, 패키지 등 기타 작업 |
| `refactor` | 기능 변화 없는 코드 개선 |
| `style` | 포맷, UI 여백 등 스타일 수정 |
| `test` | 테스트 추가 및 수정 |
| `perf` | 성능 개선 |
| `priority: high` / `medium` / `low` | 작업 우선순위 표시 (선택) |

### 자주 쓰는 `scope` 예시
- **JevRa-Server**: `server`, `profile`, `entity`, `graph`, `search`, `review`, `auth`, `infra`, `db`
- **JevRa-Client**: `client`, `upload`, `graph`, `search`, `review`, `pm`, `dashboard`
- **JevRA-AI**: `agent`, `parser`, `preprocess`, `jev`, `search`, `eval`
