# Git Flow

이 저장소는 `main`과 `develop`을 장기 브랜치로 사용합니다.

## 브랜치 역할

| 브랜치 | 시작점 | 병합 대상 | 용도 |
|---|---|---|---|
| `main` | - | - | 배포 가능한 안정 버전 |
| `develop` | `main` | `main`(release 경유) | 다음 릴리스 통합 |
| `feature/{ID}-{short-name}` | `develop` | `develop` | 기능 개발 |
| `fix/{ID}-{short-name}` | `develop` | `develop` | 일반 버그 수정 |
| `docs/{ID}-{short-name}` | `develop` | `develop` | 문서 변경 |
| `release/{version}` | `develop` | `main`, 이후 `develop` 동기화 | 배포 준비와 QA |
| `hotfix/{ID}-{short-name}` | `main` | `main`, 이후 `develop` 동기화 | 운영 긴급 수정 |

## 작업 흐름

1. 이슈 또는 Jira 작업을 준비하고 ID와 완료 조건을 확인합니다.
2. 목적에 맞는 단기 브랜치를 생성합니다.
3. 커밋은 `ID type(scope): description` 형식을 권장합니다.
4. 기능·수정·문서 브랜치는 `develop`으로 PR을 보냅니다.
5. `release/*`와 `hotfix/*`만 `main`으로 PR을 보냅니다.
6. PR에는 연결 작업, 변경 내용, 테스트 결과, 위험 요소를 기록합니다.
7. 병합 후 단기 브랜치는 삭제합니다.

`main`과 `develop`에 직접 푸시하지 않고 PR과 리뷰를 통해 병합하는 것을 원칙으로 합니다.
