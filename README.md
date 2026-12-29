# SLBE

학교를 등록하고 날짜별 급식을 조회하는 Spring Boot API입니다. 처음 조회한 식단은 나이스에서 받아 PostgreSQL에 저장합니다. 나이스에서 게시된 급식이 없음을 확인한 날짜는 평일 2분, 토·일요일 6시간이 지나면 다음 요청에서 다시 확인합니다. 오늘과 미래의 식단은 15분이 지나면 메뉴와 알레르기 정보를 함께 갱신합니다.

## 로컬 실행

JDK 25와 Docker가 필요합니다. 공용 스타터가 `../SBackEnd/sbe-spring-boot-starter`에 있는 상태에서 SLBE 폴더를 기준으로 실행합니다.

1. `.env`가 없으면 `(umask 077; cp -n .env.example .env)`로 만듭니다. 기존 파일도 소유자를 확인하고 `chmod 600 .env`를 적용한 뒤, `SLBE_DB_PASSWORD`와 나이스 인증키 `NEIS_TOKEN`을 설정합니다.
2. 같은 컴퓨터의 로컬 코어에는 `SBE_ALLOW_LOOPBACK_HTTP=true`로 연결합니다. 배포 시에는 HTTPS 주소를 사용하고 이 설정을 해제합니다. 학교 등록을 사용하려면 SBE 코어를 실행하고 `.env`에 `SBE_API_URL`, `SBE_SERVICE_ID`, `SBE_SERVICE_TOKEN`을 설정합니다.
3. 기존 DB가 예시 암호로 초기화된 경우 해당 PostgreSQL 역할에서 `\password`를 실행하고 변경한 값을 `.env`에 반영합니다. 고정 DB 포트가 필요하면 `SLBE_POSTGRES_HOST_PORT`에 호스트 포트 번호를 넣습니다.
4. 이전 설치가 `postgres:latest`를 사용했다면 기존 DB에서 `SHOW server_version;`으로 메이저 버전을 확인합니다. 공통 이미지의 메이저 버전은 18입니다. 다른 버전의 데이터는 원본 볼륨을 보관하고 새 18 볼륨으로 백업을 복원합니다.
5. Docker를 켜고 `./gradlew bootRun`을 실행합니다. 기본 설정에서는 PostgreSQL 컨테이너가 시작되고 급식 테이블이 자동으로 생성됩니다.

직접 준비한 PostgreSQL을 쓰려면 `.env`에 `SPRING_DOCKER_COMPOSE_ENABLED=false`를 설정하고, `SPRING_DATASOURCE_URL`, `SPRING_DATASOURCE_USERNAME`, `SPRING_DATASOURCE_PASSWORD`에 SLBE 전용 DB의 접속 정보를 지정합니다.

## 코어에 연결하기

최초 연결 시 `core.services.manage` 권한이 있는 관리자 세션으로 코어에 SLBE를 등록합니다. 아래 명령은 SLBE 폴더에서 `zsh`로 실행하며, `jq`가 필요합니다. 이미 등록된 활성 서비스는 기존 ID를 사용합니다. [`SBackEnd` 서비스 등록 안내](../SBackEnd/docs/HowToContain.md)

```zsh
CORE_URL=http://127.0.0.1:8080/api/sbe
SLBE_CODE=slbe  # .env의 SLBE_SERVICE_CODE와 같은 값
read -rs 'ADMIN_TOKEN?관리자 accessToken: '; echo
curl -fsS "$CORE_URL/admin/services" \
  -H @<(printf 'Authorization: Bearer %s\n' "$ADMIN_TOKEN") \
  --json "$(jq -n --arg code "$SLBE_CODE" '{code:$code,name:"학교 급식 서비스"}')"

read -r 'PROJECT_ID?등록 응답의 id: '
read -r 'REVISION?등록 응답의 revision: '
curl -fsS -X PUT "$CORE_URL/admin/services/$PROJECT_ID/status" \
  -H @<(printf 'Authorization: Bearer %s\n' "$ADMIN_TOKEN") \
  --json "$(jq -n --argjson revision "$REVISION" '{expectedRevision:$revision,active:true}')"
```

활성 서비스에 포트 보고용 `ports.report`와 학교 등록용 `meals.manage`를 가진 계정을 발급합니다. `.env`에 `SBE_SERVICE_ID`와 `SBE_SERVICE_TOKEN`이 이미 설정되어 있으면 기존 계정을 사용합니다. 아래 명령은 두 값이 설정되지 않은 최초 연결에 사용합니다. [기존 계정의 권한 변경·토큰 교체](../SBackEnd/docs/bashCollection.md#service-accounts)

```zsh
(
  set -eo pipefail
  umask 077
  touch .env
  chmod 600 .env
  SERVICE_TOKEN=$(curl -fsS "$CORE_URL/admin/services/$PROJECT_ID/accounts" \
    -H @<(printf 'Authorization: Bearer %s\n' "$ADMIN_TOKEN") \
    --json '{"name":"slbe-local","scopes":["ports.report","meals.manage"]}' \
    | jq -er '.accessToken | strings | select(length > 0)')
  printf '\nSBE_SERVICE_ID=%s\nSBE_SERVICE_TOKEN=%s\n' "$PROJECT_ID" "$SERVICE_TOKEN" >> .env
)
```

SLBE를 실행한 뒤 코어의 포트 목록에서 `serviceCode: slbe`와 기본 HTTP 포트 `8081`을 확인합니다. 학교를 등록할 사용자에게 `school.meals.manage`를 부여하고 SLBE를 대상으로 위임 토큰을 발급합니다. [코어 포트 목록 조회](../SBackEnd/docs/bashCollection.md#check-using-ports) · [위임 토큰 발급](docs/API.md#auth)

## 코어에서 OpenAPI 보기

SLBE `.env`의 `SBE_DOCS_SOURCE_TOKEN`에 영문·숫자·`_`·`-`로 이루어진 32~128자의 비밀값을 설정합니다. 코어 운영 설정의 `sbe.api-docs.sources`에 SLBE의 서비스 코드, 접속 주소, 같은 토큰을 설정합니다. 예시는 코어 실행 환경에서 `SLBE_DOCS_TOKEN`에 해당 값을 제공하는 경우입니다.

```yaml
sbe:
  api-docs:
    sources:
      slbe:
        origin: http://127.0.0.1:8081
        token: ${SLBE_DOCS_TOKEN}
```

설정을 별도 YAML 파일에 저장했다면 코어를 실행할 때 `SPRING_CONFIG_ADDITIONAL_LOCATION=file:/경로/서비스-문서.yaml`로 읽을 파일을 지정합니다. `origin`에는 호스트와 포트까지만 입력하고 원격 연결에는 HTTPS를 사용합니다. `SLBE_SERVICE_CODE`를 바꿨다면 설정의 `slbe` 키에도 같은 코드를 사용합니다. 설정을 적용한 뒤 두 서비스를 재시작하면 코어의 `/api/sbe/admin/api-docs`에서 로그인해 명세를 볼 수 있습니다.

## API 사용 예시

**학교 등록** — `DELEGATION_TOKEN`에는 `meals.manage` 권한이 있는 사용자 위임 토큰을 넣습니다.

```sh
printf 'Authorization: Bearer %s\n' "$DELEGATION_TOKEN" | curl -X POST 'http://localhost:8081/api/slbe/schools' \
  -H @- \
  -H 'Content-Type: application/json' \
  -d '{"name":"수원고등학교"}'
```

**급식 조회** — 등록 응답의 학교 ID가 `1`인 예시입니다. 인증 없이 조회할 수 있고, 해당 날짜에 게시된 급식이 없으면 `[]`를 반환합니다.

```sh
curl 'http://localhost:8081/api/slbe/schools/1/meals?date=2026-04-06'
```
