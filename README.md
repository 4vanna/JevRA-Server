# JevRa-be

JevRA 서비스의 Spring Boot 백엔드 서버입니다.

## 개발 환경

- Java 17
- Gradle Wrapper 사용

## 빌드

```bash
./gradlew build
```

## 로컬 실행

```bash
./gradlew bootRun
```

- 기본 포트: 8080
- 현재 기본 서버 기동에는 별도 환경변수가 필요하지 않습니다.
- DB와 AI 서버 연결 설정은 연동 작업 시 추가합니다.

## 상태 확인

```bash
curl http://localhost:8080/health
```

정상 응답:

```json
{"status":"ok"}
```

현재 상태 확인 API는 서버의 HTTP 응답 여부를 확인합니다.
DB와 외부 서비스 연결 상태는 검사하지 않습니다.

## 환경변수

현재 기본 서버 실행에는 별도 환경변수가 필요하지 않습니다.
사용 가능한 변수의 예시는 `.env.example`을 참고합니다.

| 변수 | 기본값 | 용도 |
|---|---|---|
| SERVER_PORT | 8080 | 서버 실행 포트 |

포트 변경 예시:

```bash
SERVER_PORT=8082 ./gradlew bootRun
```

현재 실행 구성은 `.env` 파일을 자동으로 읽지 않습니다.
로컬 실행 시에는 위와 같이 환경변수를 명령 앞에 지정합니다.

DB와 AI 서버 연결은 아직 구현되지 않았으며,
연결 주소와 인증정보 설정은 해당 연동 작업에서 추가합니다.