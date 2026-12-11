# 설정 · 환경 변수

> README에서 옮긴 전체 설정입니다. 로컬 실행에 꼭 필요한 값은 [README](../README.md#환경-변수)를 봅니다.

## 환경 변수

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
| `AI_CHAT_READ_TIMEOUT` | `90s` | 챗봇 AI 응답 대기 시간 (Ingress 120초보다 짧게) |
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

