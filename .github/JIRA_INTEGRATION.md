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
