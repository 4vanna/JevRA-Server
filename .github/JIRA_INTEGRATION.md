# Jira–GitHub 연동 확인 (Server)

이 문서는 Server 저장소에서 Jira 연결을 검증하기 위한 PR에 포함됩니다.

- Jira 작업: `ZEV-1`
- 작업 브랜치: `feature/ZEV-1-jira-integration-server`
- PR 대상: `develop`

## 팀 사용법

1. Jira에서 담당 작업을 확인하고 키(예: `ZEV-12`)를 복사합니다.
2. `develop`에서 `feature/ZEV-12-작업명` 브랜치를 만듭니다.
3. 커밋 메시지와 PR 제목에도 같은 키를 포함합니다.
4. PR의 변경 내용과 테스트 결과를 작성하고 리뷰를 요청합니다.
5. Jira의 개발 화면에서 PR 연결을 확인합니다. 병합 후 Jira 완료 기준을 점검하고 상태를 갱신합니다.

이 검증 PR은 설정 확인용입니다. 애플리케이션 코드나 실제 테스트 실행 환경은 아직 저장소에 없습니다.
## GitHub Issue 사용법

- Jira는 기능과 일정의 기준입니다. 저장소별 구현 작업이나 버그를 GitHub Issue로 나누고, 제목에 같은 Jira 키(예: `[ZEV-12]`)와 본문에 Jira 링크를 적습니다.
- Issue에는 담당자, 작업 종류 라벨(`feat`, `fix`, `docs` 등), 우선순위 라벨 하나를 지정합니다.
- PR 제목에도 Jira 키를 적고, 해당 저장소 Issue를 완료하는 PR이면 본문에 `Closes #이슈번호`를 적습니다. `develop`이 기본 브랜치이므로 이 PR이 병합되면 해당 Issue가 닫힙니다.
- 조직 공통 작업은 AI 저장소의 공통 Issue 하나를 참조합니다. 세 저장소 PR 중 하나만 병합해 공통 Issue를 닫지 않도록 `Closes` 대신 이슈 링크를 적습니다.
- GitHub Issue의 본문·상태는 Jira 티켓에 자동 복제되지 않습니다. Jira 완료는 전체 완료 기준을 확인한 뒤 담당자가 갱신합니다.
