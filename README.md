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


## Docker 실행

Docker가 실행 중인 환경에서 저장소 루트에서 진행합니다.

### 이미지 빌드

```bash
docker build -t jevra-be:local .
```

### 컨테이너 실행

```bash
docker run -d --name jevra-be-check -p 8083:8080 jevra-be:local
```

- 로컬 접속 포트: 8083
- 컨테이너 내부 포트: 8080
- 기본 서버 실행에 필요한 별도 환경변수: 없음

### 상태 확인

```bash
curl http://localhost:8083/health
```

정상 응답:

```json
{"status":"ok"}
```

### 테스트 컨테이너 종료 및 삭제

```bash
docker stop jevra-be-check
docker rm jevra-be-check
```

### 검증 결과

- Docker 이미지 빌드 성공
- 컨테이너 실행 후 `/health` 정상 응답 확인

현재 검증 범위는 기본 서버 기동과 HTTP 응답이며,
DB 및 AI 서버 연동은 후속 작업에서 진행합니다.
