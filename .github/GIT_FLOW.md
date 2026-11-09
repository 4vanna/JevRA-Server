# Git 및 이슈 관리 컨벤션

## 1. 브랜치 전략 (간소화 Git Flow)

`main`과 `develop`을 장기 브랜치로 사용합니다.

```
feat/ZEV-12-3-graph-api ─┐
fix/ZEV-15-4-parser-bug ─┼─▶ develop ──(배포/발표 시점)──▶ main
docs/ZEV-5-2-readme     ─┘
```

| 브랜치 | 시작점 | 병합 대상 | 역할 |
|---|---|---|---|
| `main` | - | - | 배포/발표 가능한 안정 버전 (`develop`에서만 머지) |
| `develop` | `main` | `main` | 기본 통합 브랜치. 모든 작업 브랜치는 여기서 만들고 여기로 머지 |
| `<type>/ZEV-<번호>-<short-name>` | `develop` | `develop` | 이슈 1개당 작업 브랜치 1개 (`feat`, `fix`, `chore`, `docs`, `refactor` 등) |
| `hotfix/ZEV-<번호>-<short-name>` | `main` | `main`, `develop` | 운영 긴급 수정 |

### 금지 사항
- `main`, `develop`에 직접 push 하지 않는다. 반드시 PR로 머지한다.
- `main`, `develop`을 삭제하거나 force push 하지 않는다.

---

## 2. 언제 GitHub Issue를 만드는가? (`1 PR = 1 Issue` 원칙)

코드를 작성하거나 문서를 수정해 PR을 올리기 전에는 **반드시 먼저 GitHub Issue를 발행**합니다.

| 상황 (언제 만드나?) | 사용하는 템플릿 | 라벨 | 이슈 제목 예시 |
|---|---|---|---|
| **1. 초기 세팅 / 환경 구성 / 빌드·인프라 설정**<br/>• 프로젝트 초기 생성, `.gitignore`, Docker Compose(`PostgreSQL`, `Neo4j`)<br/>• 의존성 추가, CI/CD, 폴더 구조 변경 | **작업 (`task.md`)** | `chore` | `chore(server): Spring Boot 프로젝트 및 .gitignore 설정 (ZEV-3)`<br/>`chore(infra): PostgreSQL·Neo4j Docker Compose 설정 (ZEV-4)` |
| **2. 문서 추가 및 수정**<br/>• README 실행 방법, 컨벤션, API 명세, DB/그래프 스키마 문서 | **작업 (`task.md`)**<br/>*(제목 `docs`로 변경)* | `docs` | `docs(readme): 로컬 실행 및 환경 변수 가이드 추가 (ZEV-5)` |
| **3. 새로운 기능 개발 (WBS / 요구사항 단위)**<br/>• 한 번에 리뷰 가능한 단위(API 1~2개, 화면 1개, 파이프라인 노드 1개)로 분리<br/>• 개요에 관련 `Jira(ZEV-번호)`, `요구사항(FR-01 등)`, `선행/후속 이슈` 명시 | **기능 요청 (`feature.md`)** | `feat`<br/>*(급하면 `priority: high`)* | `feat(graph): 인재 지식 그래프 노드·관계 조회 API 구현 (ZEV-12)`<br/>`feat(parser): 마크다운 프로필 표 파서 및 꼬리표 필터 구현 (ZEV-14)` |
| **4. 버그 수정 / 예외 처리 보완**<br/>• 의도와 다르게 동작하는 문제 발견 시 (`재현 방법 → 기대 동작 → 실제 동작` 기록) | **버그 리포트 (`bug.md`)** | `fix` | `fix(parser): HTML 엔티티(c&#35;)가 C#으로 복원되지 않는 문제 (ZEV-21)` |
| **5. 리팩터링 / UI 스타일 / 테스트 추가**<br/>• 동작 변화 없는 구조 개선(`refactor`), 화면 스타일 조정(`style`), 테스트 추가(`test`) | **작업 (`task.md`)**<br/>*(제목 타입 변경)* | `refactor`<br/>`style`<br/>`test` | `style(client): 그래프 사이드바 높이를 화면 크기에 맞게 조정 (ZEV-25)`<br/>`test(agent): 확신도 3단계 분기 단위 테스트 추가 (ZEV-26)` |

---

## 3. 작업 흐름 (Issue ➔ Branch ➔ Commit ➔ PR)

1. **이슈 발행**: GitHub에서 이슈 템플릿(`기능 요청` / `버그 리포트` / `작업`)을 골라 이슈를 생성합니다. (예: GitHub 이슈 `#12`, Jira `ZEV-15`)
2. **브랜치 생성**: 최신 `develop`에서 작업 브랜치를 만듭니다.
   ```bash
   git checkout develop && git pull origin develop
   git checkout -b <type>/ZEV-<jira번호>-<description>
   # 또는 이슈 번호 포함: git checkout -b <type>/ZEV-<jira번호>-<issue번호>-<description>
   ```
3. **작업 및 커밋**:
   - 형식: `<type>(<scope>): <subject> (#<issue-number>, ZEV-<jira-number>)`
   - 예: `feat(graph): 인재 지식 그래프 다중 홉 조회 API 추가 (#12, ZEV-15)`
4. **PR 생성 (`develop` 대상)**:
   - PR 제목: `<type>(<scope>): <subject> (#<issue-number>, ZEV-<jira-number>)`
   - PR 본문 상단에 `Closes #<issue-number>`와 `Jira: ZEV-<jira-number>`를 포함합니다.
5. **머지 후 정리**:
   - PR이 `develop`에 머지되면 GitHub 이슈(`#12`)가 자동으로 닫히고, Jira(`ZEV-15`)에 개발 이력이 자동 연동됩니다.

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
- **ZevRa-Server**: `server`, `profile`, `entity`, `graph`, `search`, `review`, `auth`, `infra`, `db`
- **ZevRa-Client**: `client`, `upload`, `graph`, `search`, `review`, `pm`, `dashboard`
- **ZevRA-AI**: `agent`, `parser`, `preprocess`, `jev`, `search`, `eval`
