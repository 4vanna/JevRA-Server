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