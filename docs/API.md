# SLBE API · 학교 등록과 급식 조회

SLBE는 학교를 등록하고 날짜별 급식을 조회하는 SBE 서브 백엔드입니다. 식단은 나이스(NEIS) 교육정보 개방 포털에서 받아 PostgreSQL에 저장한 뒤 돌려줍니다. 코어(SBackEnd)의 일반 규칙은 [SBE 코어 API 레퍼런스](../../SBackEnd/docs/CoreAPI.md)를 참고하세요.

## 목차

1. [기본 정보](#base)
2. [API 한눈에 보기](#overview)
3. [인증과 위임 토큰 받기](#auth)
4. [`POST /schools` 학교 등록](#register)
5. [`GET /schools/{schoolId}/meals` 급식 조회](#meals)
6. [응답 타입](#types)
7. [오류 응답](#errors)
8. [동작 규칙](#rules)

<a id="base"></a>

## 기본 정보

| 항목 | 값 |
| --- | --- |
| 기본 주소 | `http://127.0.0.1:8081/api/slbe` (`SERVER_ADDRESS`, `SERVER_PORT`로 변경) |
| 서비스 코드 | `slbe` (`SLBE_SERVICE_CODE`). 코어에 등록한 코드와 같아야 합니다. |
| 본문 형식 | 요청·응답 모두 JSON(UTF-8) |
| 날짜 형식 | `YYYY-MM-DD` (예: `2026-04-06`). 날짜 판단 기준은 한국 시간(`Asia/Seoul`)입니다. |
| 오류 본문 | RFC 9457 Problem Details JSON ([오류 응답](#errors)). 실제 응답에는 `detail`, `status`, `title` 필드가 옵니다. |

이 문서의 경로는 컨텍스트 경로 `/api/slbe`를 뺀 상대 경로입니다. 예를 들어 `POST /schools`의 전체 주소는 `POST http://127.0.0.1:8081/api/slbe/schools`입니다.

<a id="overview"></a>

## API 한눈에 보기

| 메서드·경로 | 인증 | 용도 | 성공 응답 |
| --- | --- | --- | --- |
| `POST /schools` | 위임 토큰 `meals.manage` | 학교를 이름 또는 나이스 코드로 등록 | `200 School` |
| `GET /schools/{schoolId}/meals?date=` | 없음(공개) | 등록된 학교의 하루 식단 조회 | `200 List<Meal>` |
| `GET /` (`/index.html`) | 없음(공개) | 급식 조회·학교 등록 웹 화면 (`http://127.0.0.1:8081/api/slbe/`) | `200 text/html` |
| `GET /v3/api-docs` | `X-SBE-Docs-Token` | 코어 운영 문서에 표시할 OpenAPI 명세 수집 | `200 application/json` |

위 경로 외의 요청은 모두 `403`으로 거부됩니다. 웹 화면은 SLBE가 직접 제공하므로 같은 출처로 API를 호출하며 별도 CORS 설정이 필요 없습니다. [코어 OpenAPI 연동 설정](../README.md#코어에서-openapi-보기)

<a id="auth"></a>

## 인증과 위임 토큰 받기

학교 등록은 사용자의 위임 토큰이 필요합니다. 급식 조회는 인증 없이 호출합니다.

1. 사용자가 코어에 로그인해 `accessToken`을 받습니다. 사용자에게는 코어 권한 `school.meals.manage`가 있어야 합니다.
2. 코어에서 SLBE용 위임 토큰을 발급받습니다. `serviceId`는 코어에 등록한 SLBE의 서비스 ID입니다.

```bash
curl -fsS -X POST http://127.0.0.1:8080/api/sbe/me/delegations \
  -H @<(printf 'Authorization: Bearer %s\n' "$ACCESS_TOKEN") \
  --json '{"serviceId":1,"scope":"meals.manage"}'
```

```json
{"token":"sbe_dlg_...","expiresAt":"2026-04-06T09:05:00+09:00"}
```

3. 응답의 `token`을 `Authorization: Bearer <token>`으로 SLBE에 보냅니다.

- 위임 토큰은 최대 5분 동안 유효하며 원래 사용자 세션이 먼저 끝나면 함께 만료됩니다.
- 토큰 형식은 `sbe_dlg_` 뒤에 43자(영문·숫자·`-`·`_`)입니다. 형식이 다르면 코어를 호출하지 않고 `401`을 반환합니다.
- SLBE는 요청마다 코어에 사용자·서비스·scope·현재 권한을 다시 확인합니다. SLBE의 서비스 계정에는 `meals.manage` scope가 부여되어 있어야 합니다. [서비스 등록·계정 발급](../README.md#코어에-연결하기)
- SLBE의 `.env`에는 `SBE_API_URL`, `SBE_SERVICE_ID`, `SBE_SERVICE_TOKEN`이 설정되어 있어야 합니다.

<a id="register"></a>

## `POST /schools` 학교 등록

학교를 이름 또는 나이스 코드로 확인해 SLBE에 등록하고, 이미 등록된 학교는 기존 ID를 돌려줍니다.

**요청 헤더**

| 헤더 | 값 |
| --- | --- |
| `Authorization` | `Bearer <위임 토큰>` (필수) |
| `Content-Type` | `application/json` (필수) |

**요청 본문** — 세 필드는 모두 선택이지만 아래 두 방식 중 하나를 만족해야 합니다. 앞뒤 공백은 제거되며 공백뿐인 값은 입력하지 않은 것으로 봅니다.

| 필드 | 타입 | 설명 |
| --- | --- | --- |
| `name` | String | 학교의 정확한 이름. 코드 쌍과 함께 보내면 이름까지 일치해야 기존 등록을 재사용합니다. |
| `educationOfficeCode` | String | 나이스 시도교육청 코드. `schoolCode`를 보낼 때는 필수이며, 이름과 함께 보내면 검색 범위를 좁힙니다. |
| `schoolCode` | String | 나이스 표준학교코드. 앞자리 0을 보존하도록 반드시 문자열로 보냅니다. |

| 방식 | 보내는 값 |
| --- | --- |
| 이름으로 등록 | `name` (필요하면 `educationOfficeCode`로 범위 지정) |
| 코드로 등록 | `educationOfficeCode` + `schoolCode` (`name` 생략 가능) |

본문은 16 KiB까지이며 JSON 객체여야 합니다.

**예시**

```bash
curl -fsS -X POST http://127.0.0.1:8081/api/slbe/schools \
  -H @<(printf 'Authorization: Bearer %s\n' "$DELEGATION_TOKEN") \
  --json '{"name":"수원고등학교"}'
```

```json
{"id":1,"name":"수원고등학교","location":"경기도 수원시 ...","educationOfficeCode":"J10","schoolCode":"7530123"}
```

**동명 학교가 여럿이면** `409`와 함께 `candidates`가 옵니다. 주소(`location`)를 확인하고 후보의 코드 쌍으로 다시 등록하세요.

```json
{
  "detail": "동명 학교가 있습니다. 주소를 확인한 뒤 educationOfficeCode와 schoolCode로 등록해 주세요.",
  "status": 409,
  "title": "Conflict",
  "candidates": [ { "name": "...", "location": "...", "educationOfficeCode": "...", "schoolCode": "..." } ]
}
```

**상태 코드**

| 코드 | 원인 |
| --- | --- |
| `200` | 등록 성공. 같은 학교를 다시 등록해도 같은 `id`를 받습니다. |
| `400` | 이름도 코드도 없음, `schoolCode`만 있고 `educationOfficeCode` 없음, JSON 객체가 아님 |
| `401` | 위임 토큰이 없거나 형식이 올바르지 않음, 코어가 토큰을 거절함 |
| `403` | 사용자에게 `meals.manage` 권한이 없거나 위임 scope가 맞지 않음 |
| `404` | 나이스에 일치하는 학교가 없음 |
| `409` | 동명 학교가 여럿임 (`candidates` 참고) |
| `413` | 본문이 16 KiB를 초과함 |
| `415` | `Content-Type`이 JSON이 아님 |
| `502` | 나이스 응답을 해석할 수 없음 |
| `503` | 코어 인증 서비스를 쓸 수 없음, 코어 연결 설정 누락, 나이스 조회 한도 도달 |

<a id="meals"></a>

## `GET /schools/{schoolId}/meals` 급식 조회

등록된 학교의 하루 식단을 조회합니다. 인증은 필요 없습니다.

| 위치 | 이름 | 타입 | 설명 |
| --- | --- | --- | --- |
| 경로 | `schoolId` | long | 학교 등록 응답의 `id` |
| 쿼리 | `date` | LocalDate | 필수. `YYYY-MM-DD` |

**예시**

```bash
curl -fsS 'http://127.0.0.1:8081/api/slbe/schools/1/meals?date=2026-04-06'
```

```json
[
  {
    "mealType": "LUNCH",
    "caloriesKcal": 652.3,
    "items": [
      {"name": "현미밥", "allergenCodes": []},
      {"name": "된장찌개", "allergenCodes": [5, 6, 9]}
    ]
  }
]
```

- 끼니는 `BREAKFAST`, `LUNCH`, `DINNER` 순서로 돌려줍니다. 게시된 급식이 없는 날은 `200 []`입니다.
- `items`는 나이스 원본의 표시 순서입니다. `allergenCodes`는 원본에 표시된 알레르기 번호이며 없으면 `[]`입니다.
- 나이스가 열량을 주지 않으면 `caloriesKcal`은 `null`입니다.

**상태 코드**

| 코드 | 원인 |
| --- | --- |
| `200` | 조회 성공 (식단이 없으면 `[]`) |
| `400` | `date`가 없거나 날짜 형식이 아님, `schoolId`가 숫자가 아님 |
| `404` | 등록되지 않은 학교 |
| `409` | 학교에 나이스 코드가 등록되어 있지 않음 |
| `502` | 나이스 응답을 해석할 수 없음 |
| `503` | 같은 날짜를 수집 중이라 16초 안에 끝나지 않았거나, 나이스 조회 한도에 도달함. 잠시 후 다시 조회하세요. |

<a id="types"></a>

## 응답 타입

| 타입 | 필드 |
| --- | --- |
| `School` | `id: long`, `name: String`, `location: String`, `educationOfficeCode: String`, `schoolCode: String` |
| `Meal` | `mealType: String` (`BREAKFAST`·`LUNCH`·`DINNER`), `caloriesKcal: BigDecimal ∪ null`, `items: List<MealItem>` |
| `MealItem` | `name: String`, `allergenCodes: List<Integer>` |

`schoolCode`와 `educationOfficeCode`는 문자열입니다. 숫자로 바꾸면 앞자리 0이 사라질 수 있습니다.

<a id="errors"></a>

## 오류 응답

오류 본문은 Spring의 Problem Details(RFC 9457) 형식입니다.

```json
{"detail":"등록되지 않은 학교입니다.","status":404,"title":"Not Found"}
```

Java 클라이언트는 `RestClientResponseException`의 `getStatusCode()`로 분기하고, `getResponseBodyAs(ProblemDetail.class)`로 `detail`을 읽을 수 있습니다. `409`의 `candidates`는 `ProblemDetail`의 `properties`에 들어 있습니다.

<a id="rules"></a>

## 동작 규칙

- **저장과 갱신.** 처음 조회한 날짜의 식단을 나이스에서 받아 저장합니다.
  - 지난 날짜는 저장된 식단이 있으면 나이스를 다시 호출하지 않습니다.
  - 오늘과 미래 날짜의 식단은 확인 후 15분이 지나면 메뉴와 알레르기 정보를 함께 갱신합니다.
  - 나이스가 정상적으로 빈 식단을 반환하면 한국 시간 기준 조회 날짜가 평일일 때 2분, 토·일요일일 때 6시간 동안 빈 목록을 반환합니다. 만료 뒤 첫 요청에서 나이스에 다시 확인합니다.
- **동시 조회.** 같은 학교·날짜를 여러 요청이나 여러 인스턴스가 동시에 조회해도 나이스 호출은 하나만 실행합니다. 나머지는 최대 16초 기다리며, 그래도 끝나지 않으면 `503`입니다. 한 인스턴스는 서로 다른 날짜를 최대 8개까지 동시에 수집합니다.
- **나이스 호출 한도.** 같은 DB를 쓰는 모든 인스턴스를 합쳐 1분에 120회, 동시에 4회까지 호출합니다. 초과하면 `503`입니다. 나이스 연결 제한 시간은 기본 3초, 읽기 제한 시간은 8초입니다(`NEIS_CONNECT_TIMEOUT`, `NEIS_READ_TIMEOUT`).
- **저장의 원자성.** 하루치 끼니와 메뉴는 한 트랜잭션으로 저장합니다. 일부만 저장되는 일은 없습니다.
- **감사.** 위임 사용자의 학교 등록·정보 변경은 `school_change_audit`에 사용자 ID와 함께 기록됩니다. 실제로 바뀐 경우만 기록합니다.
- **CSRF.** 등록 요청은 Bearer 위임 토큰으로 인증하므로 CSRF 토큰을 요구하지 않습니다.
