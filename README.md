# SLBE

학교를 등록하고 날짜별 급식을 조회하는 Spring Boot API입니다. 처음 조회한 식단은 나이스에서 받아 PostgreSQL에 저장하고, 같은 학교·날짜를 다시 조회하면 저장된 식단을 반환합니다.

## 로컬 실행

JDK 25와 Docker가 필요합니다. 공용 스타터가 `../SBackEnd/sbe-spring-boot-starter`에 있는 상태에서 SLBE 폴더를 기준으로 실행합니다.

1. `.env`가 없으면 `cp .env.example .env`로 만들고, `SLBE_DB_PASSWORD`와 나이스 인증키 `NEIS_TOKEN`을 설정합니다.
2. 학교 등록을 사용하려면 SBE 코어를 실행하고 `.env`에 `SBE_API_URL`, `SBE_SERVICE_ID`, `SBE_SERVICE_TOKEN`을 설정합니다.
3. Docker를 켜고 `./gradlew bootRun`을 실행합니다. 기본 설정에서는 PostgreSQL 컨테이너가 시작되고 급식 테이블이 자동으로 생성됩니다.

## API 사용 예시

**학교 등록** — `DELEGATION_TOKEN`에는 `meals.manage` 권한이 있는 사용자 위임 토큰을 넣습니다.

```sh
curl -X POST 'http://localhost:8081/api/slbe/schools' \
  -H "Authorization: Bearer $DELEGATION_TOKEN" \
  -H 'Content-Type: application/json' \
  -d '{"name":"수원고등학교"}'
```

**급식 조회** — 등록 응답의 학교 ID가 `1`인 예시입니다. 인증 없이 조회할 수 있고, 해당 날짜에 게시된 급식이 없으면 `[]`를 반환합니다.

```sh
curl 'http://localhost:8081/api/slbe/schools/1/meals?date=2026-04-06'
```
