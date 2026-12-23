# FairPlay API 명세서 V2

> 작성: 2026-12-08 · Notion 「API 명세서 V2」와 같은 내용
> 2026-12-11 수정: 응답 형식을 `ApiResponse<T> { code, message, data }`로 통일 (1번 공통 규칙). Notion에도 같은 날 반영

> **V2를 새로 만든 이유** — 11/26 초안은 `X-User-Id` 헤더 인증, `/api/v1`, 슬롯 기준 예약 경로, 결제 성공·실패 버튼 2개를 기준으로 썼어요. 이후 와이어프레임 V2(화면 46개), 요구사항 명세서 v2.1, ERD V2(테이블 14개)로 회원가입·검색·테스트 결제창·자동 환불·알림함이 생겨서, 경로를 고치는 것보다 처음부터 다시 쓰는 편이 나았어요. 기존 초안은 기록용으로 위 페이지에 그대로 둡니다.
>
> **기준 문서**: 요구사항 명세서 v2.1 부록 A(오류 코드)·부록 B(API 목록), ERD V2. 필드 이름은 ERD V2 컬럼을 camelCase로 바꾼 것. 구현 뒤에는 Swagger(springdoc-openapi)를 이 페이지와 대조해요.
>
> **표시 규칙**: [제안] = 이 문서에서 처음 제안한 값, 팀 확인 필요 / [명세서에 없던 것] = v2.1 부록 B에 없어서 추가한 API

## 1. 공통 규칙

| 항목 | 규칙 |
| --- | --- |
| Base URL | `/api` (버전 접두사 없음) |
| 형식 | 요청·응답 모두 JSON, UTF-8. 필드 이름은 camelCase |
| 인증 | 세션 쿠키 로그인 (Spring Security + Spring Session). 쿠키는 `HttpOnly`, `SameSite=Lax`. 로그인이 필요한 API에 세션이 없으면 401 `UNAUTHORIZED` |
| CSRF | CSRF 보호를 유지한다. SPA는 `XSRF-TOKEN` 쿠키를 읽어 상태 변경 요청의 `X-XSRF-TOKEN` 헤더로 전달한다. 이 토큰 쿠키는 JavaScript에서 읽을 수 있으며, 인증 세션 쿠키의 `HttpOnly` 규칙과 구분한다. |
| 권한 | 예약·대기·알림·즐겨찾기는 본인 것만. 세션 userId와 소유자가 다르면 403 `FORBIDDEN` |
| 응답 형식 | 성공·실패 모두 `ApiResponse<T>` 하나로 감쌈 (2026-12-11 결정): `{ "code": ..., "message": ..., "data": ... }`. 성공은 `{ "code": "OK", "message": null, "data": { ... } }`. 성공 여부는 HTTP 상태 코드로 판단하고 `success` 필드는 두지 않음. 백엔드는 컨트롤러에서 `ApiResponse.ok(dto)`로 직접 생성 |
| 응답 예시 표기 | 3~9번의 응답 예시는 `data` 안의 값만 적음. 목록은 `data`가 `{ "items": [...] }` 형태 (건수 등 부가 값을 같이 넣기 위함). 204 응답은 본문 없음 |
| 오류 응답 | `{ "code": "SLOT_FULL", "message": "자리가 마감됐어요. 대기 등록할 수 있어요", "data": { ... } }`. `message`는 화면에 그대로 띄우는 문구. 화면에 필요한 값이 있을 때만 `data`를 채우고, 없으면 `null` (예: 마감 시 현재 대기 인원) |
| 입력 오류 | 400 `INVALID_INPUT`, `data`에 `{ "fields": [{ "field": "passwordConfirm", "message": "비밀번호가 서로 달라요" }] }` |
| 날짜·시간 | ISO-8601, 서울 시간 오프셋 포함. 예: `2026-12-05T19:00:00+09:00`. 날짜만은 `2026-12-05`, 시각만은 `19:00` |
| 서버 시각 | 모든 응답 헤더에 `X-Server-Time`. 타이머는 이 값과 기기 시계의 차이로 보정. 기한 판정은 항상 DB 시각 기준 |
| 금액 | 원 단위 정수 (`6000`) |
| 상태값 | 응답에는 `HELD`, `CONFIRMED` 같은 상태값을 그대로 내리고, 화면 문구(결제 대기 · 확정 · 취소 · 만료)는 프론트에서 바꿔 표시 |
| 멱등 | 임시 예약 생성: 같은 슬롯에 진행 중인 내 예약이 있으면 새로 만들지 않고 그 예약을 200으로 반환. 결제 요청: 본문의 `idempotencyKey`(UUID, 결제창을 열 때 프론트가 생성)가 같으면 같은 결제 시도를 다시 반환 |
| 페이징 | MVP는 목록이 작아 페이징 없음. 알림만 `after`(마지막으로 받은 알림 id) 이후분 조회 |
| profile 전용 | `demo`: 시연 계정 API. `test`·`demo`: 지표 API. `test`: 장애 주입 API. 해당 profile이 아니면 404 |

CSRF 토큰은 로그인·회원가입 전에 공개 `GET /api/time`으로 발급받는다. 로그인·회원가입 성공 후 갱신된 토큰을 다음 요청부터 사용한다. 공개 POST에도 CSRF 검증을 적용하며, 토큰 누락·불일치는 비로그인 상태에서 401 `UNAUTHORIZED`, 로그인 상태에서 403 `FORBIDDEN`으로 응답한다.

## 2. 전체 목록

| 도메인 | Method | 경로 | 설명 | 화면 | 담당 | 우선순위 |
| --- | --- | --- | --- | --- | --- | --- |
| 회원 | POST | `/api/auth/signup` | 회원가입 + 바로 로그인 | AUTH-b, d | B | 상 |
| 회원 | POST | `/api/auth/login` | 로그인 | AUTH-a, c | B | 상 |
| 회원 | POST | `/api/auth/logout` | 로그아웃 | ACCOUNT-b | B | 중 |
| 회원 | GET | `/api/me` | 내 정보 | ACCOUNT-a, 헤더 | B | 중 |
| 회원 | PATCH | `/api/me` | 알림 수신 동의 변경 | ACCOUNT-a | B | 중 |
| 시연 | GET | `/api/demo/users` | 시연 계정 목록 | AUTH-a, ACCOUNT-a | B | 상 |
| 시연 | POST | `/api/demo/login/{userId}` | 시연 계정으로 로그인 · 사용자 전환 | AUTH-a, ACCOUNT-a | B | 상 |
| 공통 | GET | `/api/time` | 서버 시각 [명세서에 없던 것] | 타이머 | A | 상 |
| 시설 | GET | `/api/facilities` | 시설 검색 (조건·거리·빈자리 요약) | HOME, SEARCH | B | 상 |
| 시설 | GET | `/api/facilities/{facilityId}` | 시설 상세 · 시설 정보 · 공간 목록 | FACILITY-b, c | B | 상 |
| 시설 | GET | `/api/facilities/{facilityId}/slots` | 날짜·공간별 슬롯 | FACILITY-b | B | 상 |
| 시설 | PUT | `/api/me/favorites/{facilityId}` | 즐겨찾기 등록 | FACILITY 헤더 | C | 하 |
| 시설 | DELETE | `/api/me/favorites/{facilityId}` | 즐겨찾기 해제 | FACILITY 헤더 | C | 하 |
| 예약 | POST | `/api/reservations` | 선착순 임시 예약(HOLD) | FACILITY-b → PAY-a | A | 상 |
| 결제 | POST | `/api/reservations/{reservationId}/payments` | 테스트 결제 요청 | PAY-b | A | 상 |
| 결제 | GET | `/api/payments/{paymentId}` | 결제 시도 상태 (응답 지연 polling) | PAY-c | A | 상 |
| 예약 | POST | `/api/reservations/{reservationId}/confirm` | 무료 승계 예약 수락 | PAY-g, WAIT-b, HOME-c | A | 상 |
| 예약 | POST | `/api/reservations/{reservationId}/abandon` | 임시 예약 포기 · 배정 포기 | PAY-i, PAY-g, WAIT-b | A | 중 |
| 예약 | POST | `/api/reservations/{reservationId}/cancel` | 확정 예약 취소 + 모의 환불 | RESV-d → e, h | A | 상 |
| 내 예약 | GET | `/api/me/reservations` | 예정 · 지난 탭 목록 | RESV-a, b | B | 상 |
| 내 예약 | GET | `/api/me/reservations/{reservationId}` | 예약 상세 (결제 화면 진입에도 사용) | RESV-c, PAY, NOTI-b | B | 상 |
| 내 예약 | GET | `/api/me/reservations/active` | 홈 "결제가 필요해요" 카드 | HOME-a, c | B | 상 |
| 대기 | POST | `/api/slots/{slotId}/waitlist` | 대기 등록 | FACILITY-f | B | 상 |
| 대기 | DELETE | `/api/waitlists/{waitlistId}` | 대기 취소 | WAIT-c | B | 중 |
| 대기 | GET | `/api/me/waitlists` | 내 대기 · 순번 | WAIT-a, b | B | 상 |
| 알림 | GET | `/api/me/notifications` | 알림 목록 · 안 읽은 수 | NOTI-a, 헤더 배지 | B | 상 |
| 알림 | PATCH | `/api/notifications/{notificationId}/read` | 읽음 처리 | NOTI-a | B | 하 |
| 알림 | PATCH | `/api/me/notifications/read-all` | 모두 읽음 | NOTI-a | B | 하 |
| 측정 | POST | `/api/events` | 행동 로그 수집 | 전 화면, 랜딩 | B | 상 |
| 측정 | GET | `/api/admin/metrics` | 검증 지표 집계 | — | A | 중 |
| 랜딩 | POST | `/api/landing/signups` | 랜딩 사전 등록 [명세서에 없던 것] | LP-01-b | C | 상 |
| AI (선택) | POST | `/api/facilities/{facilityId}/rules/ask` | 이용 규정 Q&A | AI-a, b | 미정 | 하 |
| AI (선택) | POST | `/api/ai/chat` | 대화로 시설 찾기 · 이용 규정 확인 [명세서에 없던 것] | AI-c, d, e | 미정 | 하 |
| 테스트 | POST | `/api/test/events/{eventId}/republish` | 같은 이벤트 한 번 더 발행 (중복 수신 주입) [제안] | — | A | 상 |

## 3. 회원 · 시연

### POST /api/auth/signup — 회원가입

로그인 불필요. 가입에 성공하면 바로 세션을 만들어 로그인 상태로 응답해요.

```json
// 요청
{
  "email": "minsu@example.com",
  "password": "fairplay123",
  "passwordConfirm": "fairplay123",
  "name": "김민수",
  "termsAgreed": true,
  "notifyOptIn": true
}
// 201
{ "userId": 1, "email": "minsu@example.com", "name": "김민수" }
```

- 검사: 이메일 형식, 비밀번호 8자 이상 영문+숫자, 두 비밀번호 일치, `termsAgreed = true`
- 오류: 400 `INVALID_INPUT`(필드별 문구), 409 `EMAIL_DUPLICATE`
- 저장: `users.password_hash`(BCrypt), `terms_agreed_at = 지금`, `notify_opt_in`

### POST /api/auth/login — 로그인

```json
// 요청
{ "email": "minsu@example.com", "password": "fairplay123" }
// 200
{ "userId": 1, "name": "김민수" }
```

- 오류: 401 `LOGIN_FAILED` 하나만. 이메일이 없을 때와 비밀번호가 틀릴 때 코드·문구·응답 시간을 구분하지 않음 (가입 여부 노출 방지)

### POST /api/auth/logout — 로그아웃

- 응답 204. 세션만 끊고 예약·대기는 그대로

### GET /api/me · PATCH /api/me — 내 정보

```json
// GET 200
{ "userId": 1, "email": "minsu@example.com", "name": "김민수", "notifyOptIn": true, "isDemo": true }

// PATCH 요청 (바꿀 수 있는 값은 알림 수신 동의 하나)
{ "notifyOptIn": false }
// 200 → GET과 같은 형태
```

### GET /api/demo/users · POST /api/demo/login/{userId} — 시연 계정 (`demo` profile)

```json
// GET 200
{ "items": [ { "userId": 1, "name": "김민수", "email": "minsu@demo.fairplay" },
             { "userId": 2, "name": "박지은", "email": "jieun@demo.fairplay" } ] }
// POST 200 → 비밀번호 없이 해당 사용자로 세션 교체
{ "userId": 2, "name": "박지은" }
```

- `is_demo = true`인 사용자만 대상. 아니면 404

### GET /api/time — 서버 시각 [명세서에 없던 것]

```json
{ "serverTime": "2026-12-05T15:10:03.120+09:00" }
```

- 앱 첫 진입과 백그라운드 탭에서 돌아왔을 때 한 번 호출. 평소에는 응답 헤더 `X-Server-Time`으로 충분

## 4. 시설 · 검색 · 즐겨찾기

### GET /api/facilities — 시설 검색

| 파라미터 | 기본값 | 설명 |
| --- | --- | --- |
| `q` | — | 시설 이름·자치구·종목 검색어. 공백으로 나눈 모든 단어를 만족하는 시설 검색 (아래 규칙) |
| `sport` | — | 종목 (`space.sport`, 예: 테니스장). 종목 칩 |
| `date` | 오늘 | 빈자리·대기 요약 기준 날짜 (검색 날짜 칩, 지도 핀 숫자 기준) |
| `available` | false | true면 그 날짜에 예약 가능한 슬롯이 있는 시설만 |
| `timeFrom`, `timeTo` | — | 시간대 (예: `19:00`~`24:00`). 이 시간대 슬롯만 요약에 셈 |
| `lat`, `lng` | 기본 좌표 ❓ | 내 위치. 없으면 기본 좌표로 거리 계산 |
| `radiusKm` | — | 거리 필터 (예: 2) |
| `sort` | `distance` | 정렬. MVP는 거리순 하나 |
| `favorite` | false | true면 내 즐겨찾기만 (로그인 필요) |

```json
// 200
{
  "count": 6,
  "items": [
    {
      "facilityId": 12,
      "name": "응봉공원 테니스장",
      "areaName": "성동구",
      "sports": ["테니스장"],
      "lat": 37.5521,
      "lng": 127.0321,
      "distanceKm": 1.2,
      "availableSlotCount": 3,
      "waitingCount": 0,
      "favorite": true,
      "imageUrl": "/images/facility/12.jpg"
    }
  ]
}
```

- `imageUrl`: 미리 받아 둔 대표 사진의 상대 경로. 상세 응답의 `imageUrl`과 같은 값이고, 사진이 없으면 `null`
- 카드·핀 표시: `availableSlotCount > 0`이면 "오늘 빈자리 N" / 핀 "빈자리 N", 0이면 "마감 · 대기 N명" / 핀 "대기 N" (`waitingCount` = 그 날짜 슬롯들의 활성 대기 합)
- 거리: MySQL `ST_Distance_Sphere`. 좌표는 서버에 저장하지 않음
- 최근 검색어는 브라우저 저장소에만 둠 (API 없음)

#### 일반 검색어와 자치구 판정

- `q`는 앞뒤 공백을 제거하고 공백 단위로 나눈다. 비어 있으면 검색어 조건을 적용하지 않는다. 각 단어는 시설 이름·자치구·활성 공간의 종목 중 하나에 부분 일치하면 된다(OR). 시설은 모든 단어를 만족해야 한다(AND). `%`, `_`, `\`는 검색 패턴이 아닌 문자 그대로 취급한다.
- 서울 25개 자치구의 정식 이름과 `구`를 뺀 두 글자 이상 약칭은 독립된 단어일 때만 정식 이름으로 정규화한다. 예: `강남` → `강남구`, `강서` → `강서구`. `중` 한 글자는 약칭으로 인식하지 않으며 `중구`로 검색한다. `강서체육센터` 내부의 `강서`는 지역으로 판정하지 않는다.
- 예: `강남구 테니스`와 `강남 테니스`는 정규화 후 `강남구`와 `테니스` 두 단어를 모두 만족하는 시설을 찾는다. 지역 단어에도 위 OR 규칙을 적용하며, 별도의 자치구 전용 필터를 추가하지 않는다.
- 무공백 `강남구테니스`를 지역·종목으로 분해하지 않는다. 하나의 부분 일치 검색어로 처리한다.
- `sport`는 기존대로 활성 공간의 종목과 정확히 일치하며 `q`와 함께 오면 AND다. `sport`가 있으면 요약도 그 종목 공간만 센다. `q`에 종목 단어만 있어도 요약은 기존대로 시설 전체 기준이다.

#### 검색 지도 포커스

- 검색어에서 서로 다른 서울 자치구 한 곳만 식별되면 그 구 전체가 보이도록 지도 중심과 확대 수준을 맞춘다. 여러 구를 입력하면 특정 구 하나를 임의로 선택하지 않는다. 자치구가 식별되지 않는 종목·시설명 검색은 기존 현재 위치 기준 동작을 유지한다.
- 구 전체 표시 범위는 출처·이용 조건이 확인된 구 경계 자료에서 준비한다. 구현 시 자료 출처와 표시 범위 산출 근거를 함께 기록하며, 검색 결과 시설의 좌표 범위를 구 전체로 대신하지 않는다.
- 지도 포커스 좌표와 실제 내 위치 좌표를 분리한다. `lat`, `lng`, `distanceKm`, 거리순 및 `radiusKm`는 계속 실제 내 위치(없으면 기존 기본 좌표)를 기준으로 한다. 먼 구 검색과 `2km 이내` 필터를 함께 쓰면 결과가 없을 수 있다.
- 지역에 포커스한 뒤 늦게 내 위치가 도착해도 중심을 내 위치로 되돌리지 않는다. 실제 좌표를 얻으면 내 위치 표시만 갱신한다. 사용자가 지도를 움직인 뒤 같은 검색 조건을 재조회해도 중심을 덮어쓰지 않으며, 검색을 새로 제출하면 해당 검색 조건에 맞춰 다시 포커스한다.
- 사용자가 `[현재 위치로]`를 누르면 지역 검색 중에도 실제 내 위치로 이동한다. 위치 권한 거부·조회 실패 시 대체 좌표를 내 위치로 표시하지 않는다.
- 날짜·종목·빈자리·시간대·즐겨찾기 조건, 시설 상세에서 돌아오는 흐름, 결과 없음 안내와 SDK 실패 시 목록 대체는 유지한다. 홈 지도 미리보기의 중심 정책은 변경하지 않는다.
- 일반 검색은 서울 자치구 정식명·약칭까지만 지역으로 판정한다. AI 대화의 구·동·역 이름을 카카오 로컬 API로 좌표 변환하는 근접 검색과는 별도 정책이다 (AI 대화 절).

위 정책의 문서 변경은 #234, 코드 반영은 #227에서 진행한다. API 경로·파라미터·응답 필드·DB·이벤트 변경은 없다.

### GET /api/facilities/{facilityId} — 시설 상세 · 시설 정보

```json
// 200
{
  "facilityId": 12,
  "name": "응봉공원 테니스장",
  "areaName": "성동구",
  "displayAddress": "성동구 응봉공원 테니스장",
  "lat": 37.5521,
  "lng": 127.0321,
  "distanceKm": 1.2,
  "phone": "02-000-0000",
  "imageUrl": "/images/facility/12.jpg",
  "payType": "PAID",
  "targetInfo": "제한없음",
  "todayOpenTime": "06:00",
  "todayCloseTime": "22:00",
  "minPrice": 6000,
  "favorite": true,
  "spaces": [
    { "spaceId": 31, "spaceNo": 1, "name": "테니스장1", "sport": "테니스장" },
    { "spaceId": 32, "spaceNo": 2, "name": "테니스장2", "sport": "테니스장" }
  ],
  "info": {
    "hours": [ { "season": "하절기", "dayType": "평일", "open": "06:00", "close": "22:00" } ],
    "fees":  [ { "label": "평일 1시간", "amount": 3000 }, { "label": "주말·공휴일 1시간", "amount": 4000 } ],
    "feeNote": "감면 대상은 서울시 공공서비스예약 기준",
    "facilityStatus": "하드코트 2면, 야간 조명",
    "reservationOpen": "매월 15일 10시 다음 달 예약 오픈"
  },
  "cancelPolicy": { "hoursBefore": 1, "refund": "FULL" },
  "sourceUrl": "https://yeyak.seoul.go.kr/...",
  "sourceUpdatedAt": "2026-12-07"
}
```

- `info`는 `facility.info_json`을 그대로 내림. 값이 없는 항목은 키째 빼고, 화면은 그 행을 숨김
- `displayAddress`는 "구 + 시설명" (원본에 도로명 주소 없음)
- 취소 마감은 원본 안내문이 아니라 앱 정책값(`cancelPolicy`)을 표시
- 시설 정보 탭은 이 응답 하나로 그림. 원본 안내문 전문(`notice_text`)은 내리지 않음 (AI 기능 전용)

### GET /api/facilities/{facilityId}/slots — 슬롯 목록

| 파라미터 | 기본값 | 설명 |
| --- | --- | --- |
| `spaceId` | 첫 번째 공간 | 공간 선택 칩 |
| `date` | 오늘 | 날짜 칩 (오늘 ~ +7일) |

```json
// 200
{
  "facilityId": 12,
  "spaceId": 31,
  "date": "2026-12-05",
  "items": [
    { "slotId": 501, "startAt": "2026-12-05T06:00:00+09:00", "endAt": "2026-12-05T08:00:00+09:00",
      "price": 6000, "state": "PAST", "waitingCount": 0 },
    { "slotId": 507, "startAt": "2026-12-05T18:00:00+09:00", "endAt": "2026-12-05T20:00:00+09:00",
      "price": 6000, "state": "MY_RESERVATION", "waitingCount": 2, "myReservationId": 9001 },
    { "slotId": 508, "startAt": "2026-12-05T20:00:00+09:00", "endAt": "2026-12-05T22:00:00+09:00",
      "price": 6000, "state": "MY_WAITLIST", "waitingCount": 4, "myWaitlistId": 77, "myRank": 4, "myAhead": 3 }
  ]
}
```

- `state`는 서버가 계산한 5가지: `AVAILABLE`(요금 · 예약 가능) / `FULL`(마감 · 대기 N명) / `PAST`(지난 슬롯) / `MY_RESERVATION`(내 예약) / `MY_WAITLIST`(내 대기 · N번)
- 판정 순서: 지난 슬롯 → 내 예약(HELD·CONFIRMED) → 내 대기(WAITING·OFFERED) → `remaining > 0`이면 AVAILABLE → 아니면 FULL
- 남은 자리 숫자(`remaining`)와 승계 보류 수는 내리지 않음 (화면에 표시하지 않고, 승계 중인 자리를 노출하지 않기 위함)
- 순번(`myRank`)은 저장값이 아니라 조회 때 계산: 같은 슬롯의 WAITING 중 나보다 먼저 등록한 수 + 1

### PUT · DELETE /api/me/favorites/{facilityId} — 즐겨찾기

- 둘 다 204. 이미 등록된 상태에서 PUT, 이미 해제된 상태에서 DELETE를 해도 204 (멱등)
- 해제는 행을 지우지 않고 `favorite.status = INACTIVE`

## 5. 임시 예약 · 결제

### POST /api/reservations — 선착순 예약 (유료 HOLD · 무료 즉시 확정)

```json
// 요청
{ "slotId": 507 }
// 201 (새로 잡음) / 200 (이 슬롯에 이미 진행 중인 내 예약이 있어 그대로 반환)
{
  "reservationId": 9001,
  "reservationNo": "FP-1205-0012",
  "type": "NORMAL",
  "status": "HELD",
  "expiresAt": "2026-12-05T15:20:00+09:00",
  "amount": 6000
}
```

- 한 트랜잭션: 사용자 행 잠금 → 같은 날 진행 중 예약 확인 → `slot.remaining` 조건부 차감 → 예약 생성 → 상태 이력
- 서버가 `slot.price`로 무료 여부를 판정한다. 유료는 위 예시처럼 `HELD`, 무료(`price = 0`)는 결제 없이 `CONFIRMED`로 생성하고 `confirmed_at = NOW(6)`을 기록한다. 무료 응답은 같은 필드에서 `status: "CONFIRMED"`, `expiresAt: null`, `amount: 0`이며 payment 행은 만들지 않는다.
- 무료 버튼 문구는 "예약 확정"이며 성공하면 확정 상세로 이동한다. 한도·정원·중복 요청 규칙은 유료와 동일하다.
- 오류
  - 409 `SLOT_FULL` + `data: { "waitingCount": 3 }` → 바텀시트 "등록하면 4번"
  - 409 `DAILY_LIMIT_EXCEEDED` (같은 날 HELD·CONFIRMED 1건 이상)
  - 409 `INVALID_STATE` — 지난 슬롯, 운영 중이 아닌 슬롯 [제안]

### POST /api/reservations/{reservationId}/payments — 테스트 결제

```json
// 요청
{ "scenario": "APPROVE", "idempotencyKey": "3f2b6c1e-8d2a-4c7f-9a51-2e0b7d3f9c10" }
```

| scenario | 결과 | HTTP | 응답 |
| --- | --- | --- | --- |
| `APPROVE` | 결제 승인, 예약 확정 | 200 | `{ "paymentId": 41, "status": "APPROVED", "reservationStatus": "CONFIRMED" }` |
| `FAIL` | 결제 실패, 자리는 유지 | 200 | `{ "paymentId": 42, "status": "FAILED", "reservationStatus": "HELD", "expiresAt": "..." }` |
| `DELAY` | 결과 대기 | 202 | `{ "paymentId": 43, "status": "PENDING", "reservationStatus": "HELD", "expiresAt": "..." }` |

- 단계별 적용 범위: #47에서는 `APPROVE`·`FAIL`을 구현한다. #48 완료 전 `DELAY` 요청은 400 `INVALID_INPUT`으로 거절하며, 입력 오류의 `data.fields`에 `scenario`를 표시한다. #48에서 이 임시 제한을 제거하고 위 표의 `DELAY` 202 응답과 아래 지연 결제 처리를 구현한다.
- 무료 예약에는 결제 API를 호출하지 않는다. 무료 예약에 결제를 요청하면 409 `INVALID_STATE`로 거절하고 payment 행을 남기지 않는다. 무료 일반 예약은 위 생성 API로 즉시 확정하고, 무료 승계 예약은 배정 뒤 10분 안에 아래 `/confirm` API로 수락한다.
- 같은 `idempotencyKey`로 다시 오면 새 결제 시도를 만들지 않고 처음 결과를 같은 형태로 반환. 같은 키가 다른 예약에 쓰이면 400 `INVALID_INPUT`
- 승인 판정: `UPDATE reservation SET status='CONFIRMED' WHERE id=? AND status='HELD' AND expires_at > NOW(6)`. 승계 예약이면 연결된 대기도 `ASSIGNED`
- `DELAY`: `payment.pg_respond_at = 지금 + 지연 시간`(requirements 정책값 "결제 응답 지연 시간")으로 저장하고, 앱 안 지연 결제 처리기가 그 시각이 지나면 승인 처리. 예약이 이미 만료면 `REFUNDED`(사유 `LATE_APPROVAL`) + `REFUNDED` 알림
- 오류
  - 409 `PAYMENT_EXPIRED` + `data: { "type": "NORMAL" }` — 기한 지남. `type`이 `SUCCESSION`이면 승계 문구 (PAY-e / PAY-h)
  - 409 `PAYMENT_IN_PROGRESS` + `data: { "paymentId": 43 }` — 결과를 기다리는 결제가 이미 있음
  - 409 `INVALID_STATE` — 이미 확정·취소된 예약

### POST /api/reservations/{reservationId}/confirm — 무료 승계 예약 수락

- 인증 필수. 요청 본문 없음. 서버가 슬롯 가격 0원과 본인 소유의 `SUCCESSION` 예약인지 검사한다. 유료 예약과 일반 예약에는 사용할 수 없다.
- DB `NOW(6)` 기준 `HELD AND expires_at > NOW(6)`이고 연결된 대기가 `OFFERED`일 때만 예약을 `CONFIRMED`(`confirmed_at = NOW(6)`), 대기를 `ASSIGNED`로 조건부 UPDATE한다. 두 상태 변경과 이력은 같은 트랜잭션에 반영한다. payment·환불 기록은 만들지 않으며 정원 카운터를 다시 차감하지 않는다.
- 같은 무료 승계 예약의 수락이 이미 성공했고 현재 `CONFIRMED`라면 200으로 같은 예약을 반환한다. 중복 수락은 상태·이력을 추가하지 않는다. 수락·만료·포기 경합은 슬롯 → 대기 잠금 순서와 조건부 UPDATE로 한쪽만 반영한다.

```json
// 200 — 생성 API와 같은 예약 응답. expiresAt은 배정 당시 수락 기한을 기록으로 유지
{
  "reservationId": 9002,
  "reservationNo": "FP-1205-0013",
  "type": "SUCCESSION",
  "status": "CONFIRMED",
  "expiresAt": "2026-12-05T18:26:30+09:00",
  "amount": 0
}
```

- 오류: 비로그인 401 `UNAUTHORIZED`, 남의 예약 403 `FORBIDDEN`, 없는 예약 404 `NOT_FOUND`.
- 409 `INVALID_STATE`: 유료·일반 예약, 기한 정각 이후의 미확정 예약, 만료·포기·취소 상태 또는 연결 대기가 수락 가능한 상태가 아님. 기한 비교는 Java 시각을 사용하지 않는다.

### GET /api/payments/{paymentId} — 결제 시도 상태

```json
// 200
{
  "paymentId": 43,
  "reservationId": 9003,
  "scenario": "DELAY",
  "status": "REFUNDED",
  "amount": 6000,
  "requestedAt": "2026-12-05T15:19:40+09:00",
  "respondedAt": "2026-12-05T15:20:10+09:00",
  "refundedAt": "2026-12-05T15:20:10+09:00",
  "refundReason": "LATE_APPROVAL",
  "reservationStatus": "EXPIRED"
}
```

- 오류: 비로그인 401 `UNAUTHORIZED`, 남의 결제 403 `FORBIDDEN`, 없는 결제 404 `NOT_FOUND`
- `respondedAt`·`refundedAt`·`refundReason`은 값이 없으면 `null` (`PENDING`이면 셋 다 null, `APPROVED`면 `refundedAt`·`refundReason` null). `refundReason`은 `LATE_APPROVAL` / `RESERVATION_CANCELLED`
- PAY-c에서 [제안] 2초마다 polling. `status`가 `PENDING`이 아니면 멈추고 결과 화면으로 (APPROVED → 확정 상세, REFUNDED → PAY-f)

### POST /api/reservations/{reservationId}/abandon — 임시 예약 포기 · 배정 포기

```json
// 200
{ "reservationId": 9001, "status": "EXPIRED", "closeReason": "ABANDONED" }
```

- HELD이고 기한 전(`expires_at > NOW(6)`)일 때만. 기한 정각부터는 Scheduler가 아직 만료 처리하지 않았어도 409 `INVALID_STATE` (결제 승인·무료 수락과 같은 경계). 기한 만료와 똑같이 처리: 일반 예약은 자리 반환, 승계 예약은 대기를 `OFFER_EXPIRED`로 바꾸고 `slot.pending_assignment + 1` 한 뒤 다음 순번에게 넘김(`OfferExpired` 이벤트)
- 결과를 기다리는 결제가 있으면 409 `PAYMENT_IN_PROGRESS` (포기 직후 승인이 도착해 자동 환불되는 경우를 줄이기 위함). 결제 요청 API와 달리 `data`는 없다 — 화면은 예약 상세를 다시 조회해 결과 대기(PAY-c)를 보여 준다
- 오류: 409 `INVALID_STATE` (이미 확정·만료)

### POST /api/reservations/{reservationId}/cancel — 확정 예약 취소

```json
// 200
{ "reservationId": 9001, "status": "CANCELLED", "handOver": "WAITLIST", "refundAmount": 6000 }
```

- 한 트랜잭션: 예약 `CANCELLED` → 승인된 결제 `REFUNDED`(사유 `RESERVATION_CANCELLED`) → `slot.pending_assignment + 1` → `ReservationCancelled` 이벤트를 Outbox에 저장
- 무료 예약은 결제·환불 기록 없이 정상 취소하며 `refundAmount: 0`을 반환한다. 취소 마감, 예약 이력, 승계 보류, Outbox 처리는 동일하게 적용한다.
- 취소자에게 가는 `HANDED_OVER` 알림은 여기서 만들지 않고, 이벤트를 소비해 대기자에게 실제로 배정했을 때 만듦 (`docs/events.md`)
- `handOver`: 취소 시점에 WAITING 대기자가 있으면 `WAITLIST`(RESV-e "대기 1순위에게 넘어가요"), 없으면 `OPEN`(RESV-h). 실제 배정은 비동기라 "넘어갔어요"로 단정하지 않음
- 오류: 409 `CANCEL_DEADLINE_PASSED` (이용 1시간 전부터), 409 `INVALID_STATE` (확정 상태가 아님)

## 6. 내 예약

### GET /api/me/reservations?tab=upcoming|past — 목록

```json
// 200 (tab=upcoming)
{
  "counts": { "upcoming": 3, "past": 4 },
  "items": [
    {
      "reservationId": 9002,
      "reservationNo": "FP-1205-0013",
      "type": "SUCCESSION",
      "status": "HELD",
      "expiresAt": "2026-12-05T18:26:30+09:00",
      "slot": { "slotId": 508, "facilityId": 12, "facilityName": "응봉공원 테니스장",
                "spaceName": "테니스장1", "startAt": "...", "endAt": "...", "price": 6000 },
      "latestPaymentStatus": "PENDING"
    }
  ]
}
```

- `upcoming`: HELD, 그리고 이용이 끝나지 않은 CONFIRMED(이용 중 포함). HELD를 먼저(남은 시간순), CONFIRMED를 이용 일시순으로. 화면에서 "결제가 필요해요" / "다가오는 예약"으로 묶음
- 무료 승계 `HELD`는 "예약 확정이 필요해요"로 안내한다. 무료 일반 예약은 즉시 확정되므로 HELD 목록에 들어가지 않는다. 무료 취소에는 환불이 없으므로 "환불 완료" 대신 "취소 완료", 무료 승계 기한 만료는 "수락 기한 지남"으로 표시한다.
- `past`: 이용이 끝난 CONFIRMED, CANCELLED, EXPIRED. 이용 일시 최신순. 월별 묶음은 프론트
- 지난 탭 부가 문구용 필드: `closeReason`, `refunded`(boolean), `refundAmount` → "이용 완료" / "환불 완료" / "결제 기한 지남 · 환불 완료"

### GET /api/me/reservations/{reservationId} — 상세

```json
// 200
{
  "reservationId": 9001,
  "reservationNo": "FP-1205-0012",
  "type": "NORMAL",
  "status": "CONFIRMED",
  "holderName": "김민수",
  "slot": { "slotId": 507, "facilityId": 12, "facilityName": "응봉공원 테니스장",
            "spaceName": "테니스장1", "startAt": "2026-12-05T18:00:00+09:00",
            "endAt": "2026-12-05T20:00:00+09:00", "price": 6000 },
  "expiresAt": "2026-12-05T15:20:00+09:00",
  "confirmedAt": "2026-12-05T15:12:31+09:00",
  "cancelDeadline": "2026-12-05T17:00:00+09:00",
  "cancellable": true,
  "closedAt": null,
  "closeReason": null,
  "latestPayment": { "paymentId": 41, "status": "APPROVED", "amount": 6000 },
  "waitlist": null
}
```

- 확정 상세(RESV-c), 결제 화면(PAY-a/g, `/pay/{reservationId}` 딥링크), 지난 알림 열기(NOTI-b)가 모두 이 API로 그림
- 결제 화면 진입 시 `status`가 HELD가 아니면 결제 화면 대신 결과 화면: 승계 예약이 만료면 NOTI-b "이미 다음 대기자에게 넘어간 자리예요"
- 승계 예약이면 `waitlist: { "waitlistId": 77, "status": "OFFERED" }`
- `expiresAt`은 nullable이다. 무료 일반 예약은 null이며 무료 승계 HELD는 수락 기한이 있다. 승계 확정 뒤에는 기존 기한을 기록으로 유지하되 만료 판정은 HELD에만 적용한다. 무료 예약의 `latestPayment`는 null이다.

### GET /api/me/reservations/active — 홈 결제 필요 카드

```json
// 200 — HELD만. 없으면 items가 빈 배열이고 카드 영역을 숨김
{ "items": [ { "reservationId": 9002, "type": "SUCCESSION", "expiresAt": "...",
               "slot": { ... }, "amount": 6000, "latestPaymentStatus": null } ] }
```

- 10초 polling. `type`으로 카드 제목 분기 (NORMAL "진행 중인 예약" / SUCCESSION "대기했던 자리가 잡혔어요")
- 무료 승계 HELD도 이 목록에 포함하며 "예약 확정" 버튼과 남은 수락 시간을 보여 준다. 결제 화면·테스트 결제창은 표시하지 않는다.

## 7. 대기

### POST /api/slots/{slotId}/waitlist — 대기 등록

```json
// 201
{ "waitlistId": 77, "status": "WAITING", "rank": 4, "ahead": 3 }
```

- 한 트랜잭션: 사용자 행 잠금 → 내 활성 대기 수 확인 → 슬롯 상태 확인 → 등록
- 오류
  - 409 `SLOT_AVAILABLE` — 아직 예약 가능한 자리가 있음
  - 409 `WAITLIST_DUPLICATE` — 같은 슬롯에 이미 대기 중. 같은 슬롯에 내 예약이 있을 때도 이 코드 [제안, 문구 ❓]
  - 409 `WAITLIST_LIMIT_EXCEEDED` — 활성 대기(WAITING·OFFERED) 3건
- 같은 날 예약 한도는 등록할 때 보지 않음. 자리가 배정될 때 한도에 걸리면 그 대기는 `SKIPPED_LIMIT`로 건너뜀

### DELETE /api/waitlists/{waitlistId} — 대기 취소

- 응답 204. WAITING일 때만. 자리가 배정된 OFFERED 상태는 대기 취소가 아니라 `POST /api/reservations/{id}/abandon`(배정 포기)
- 오류: 409 `INVALID_STATE`

### GET /api/me/waitlists — 내 대기 · 순번

```json
// 200
{
  "activeCount": 2,
  "limit": 3,
  "items": [
    { "waitlistId": 78, "status": "OFFERED", "reservationId": 9002, "expiresAt": "...",
      "slot": { ... } },
    { "waitlistId": 77, "status": "WAITING", "rank": 2, "ahead": 1, "slot": { ... } }
  ]
}
```

- OFFERED를 맨 위로, 그 아래 WAITING은 등록순. OFFERED가 있으면 화면 상단 배너 + [결제하러 가기]
- 무료 승계는 동일한 `OFFERED`·`SUCCESSION HELD`로 배정하고 기한은 DB `NOW(6)`부터 10분이다. 배정만으로 확정하지 않는다. 버튼은 [예약 확정]이며 기한 안에 본인이 수락해야 `CONFIRMED`·`ASSIGNED`로 바뀐다. payment 행은 만들지 않는다.
- 무료 승계 수락은 `status='HELD' AND expires_at > NOW(6)` 조건부 UPDATE로만 확정한다. 만료·포기와 수락이 경합해도 한쪽만 성공해야 하며 같은 트랜잭션에서 예약·대기 상태와 이력을 반영한다. 기한 정각부터는 수락할 수 없고 기존 만료·포기 흐름으로 다음 대기자에게 넘긴다.
- 10초 polling. 순번은 조회 때 계산

## 8. 알림

### GET /api/me/notifications — 목록 · 안 읽은 수

| 파라미터 | 설명 |
| --- | --- |
| `after` | 마지막으로 받은 알림 id. 있으면 그 뒤에 생긴 알림만 (10초 polling용) |

```json
// 200
{
  "unreadCount": 1,
  "items": [
    { "notificationId": 301, "type": "OFFERED", "title": "자리가 잡혀 있어요",
      "body": "응봉공원 테니스장 · 12/5 (금) 20:00 · 10분 안에 결제하세요",
      "reservationId": 9002, "read": false, "createdAt": "2026-12-05T18:16:30+09:00" }
  ]
}
```

- `type`: `OFFERED` / `OFFER_EXPIRED` / `HANDED_OVER` / `REFUNDED`. 대기 순번 변경 알림은 없음
- 제목·본문은 알림을 만든 시점 문구를 저장한 값 그대로
- 무료 승계 OFFERED 알림은 "10분 안에 예약을 확정하세요"로 안내한다. 무료 승계 OFFER_EXPIRED는 수락 기한 만료로 안내하며 결제·환불 문구를 사용하지 않는다.
- OFFER_EXPIRED 제목은 유료 "결제 기한이 지나 자리가 다음 순서로 넘어가요", 무료 "수락 기한이 지나 자리가 다음 순서로 넘어가요". 다음 대기자가 없으면 일반 예약으로 열리고, 배정은 비동기라 "넘어갔어요"로 단정하지 않는다. `HANDED_OVER` "다음 대기자에게 넘어갔어요"는 실제로 배정한 뒤에만 만든다 알림 진입 시 예약 상세의 가격·상태·기한을 다시 조회해 무료 수락 또는 확정 결과를 보여 준다.
- 오늘 / 이번 주 / 이전 묶음은 프론트. `unreadCount`는 헤더 종 배지에도 사용

### PATCH /api/notifications/{notificationId}/read · PATCH /api/me/notifications/read-all

- 둘 다 204, 이미 읽은 알림이어도 204

## 9. 측정 · 랜딩 · 선택 기능 · 테스트

### POST /api/events — 행동 로그

```json
// 요청 (로그인 없어도 받음)
{ "sessionId": "ut-07", "name": "reserve_click", "props": { "slotId": 507 } }
// 202
```

- 이름: `reserve_click`, `waitlist_click`, `pay_click`, `pay_retry_click`, `notification_open`, `home_card_click`, `slot_list_refresh`, `search_submit` / 랜딩 `hero_cta_click`, `signup_submit`, `usability_optin`
- 정해진 이름이 아니면 400 `INVALID_INPUT`

### POST /api/landing/signups — 랜딩 사전 등록 [명세서에 없던 것]

```json
// 요청
{ "email": "user@example.com", "segment": "both", "sport": "테니스",
  "usabilityOptIn": true, "headlineVariant": "A",
  "utmSource": "instagram", "utmMedium": "story", "utmCampaign": "pre-launch" }
// 201
```

- 이미 등록된 이메일이면 [제안] 새로 만들지 않고 201 그대로 (랜딩에 중복 안내 화면이 없고, 등록 여부를 드러내지 않기 위함)

### GET /api/admin/metrics — 검증 지표 (`test`·`demo` profile)

```json
// 200
{
  "retryConfirmRate": 0.83,
  "waitlistChoiceRate": 0.71,
  "successionPayRate": 0.75,
  "successionDelayMs": { "p50": 1200, "p95": 3100 },
  "seatMismatchCount": 0,
  "limitMismatchCount": 0,
  "lateApprovalRefundCount": 12,
  "lateApprovalDoubleConfirmCount": 0
}
```

- 모두 `status_history`, `event_log`, `payment`, `slot` SQL 집계. 불일치 건수는 ERD V2 "데이터 정합성 검사 쿼리"와 같은 식

### POST /api/facilities/{facilityId}/rules/ask — 이용 규정 Q&A (선택 기능)

```json
// 요청
{ "question": "비 오면 환불돼요?" }
// 200 — 근거를 찾은 경우
{ "answered": true, "answer": "우천으로 이용하지 못하면 …",
  "sources": [ { "title": "환불 안내", "excerpt": "우천 시 …" } ] }
// 200 — 근거를 못 찾은 경우 (추측해서 답하지 않음)
{ "answered": false, "answer": null, "sources": [], "phone": "02-000-0000" }
```

- 로그인 필요 (LLM 호출 비용 보호). 비로그인 401 `UNAUTHORIZED`
- `question`은 앞뒤 공백을 뺀 1~200자. 위반 시 400 `INVALID_INPUT`
- 없는 시설 404 `NOT_FOUND`
- 근거 문서 = `facility.notice_text`(원본 안내문). 임베딩 검색 없이 안내문을 LLM에 그대로 전달 (20,000자를 넘으면 앞 20,000자)
- `sources[].excerpt`는 원문에 있는 문장만 내림 (공백 차이는 무시하고 서버가 확인). 확인된 인용이 하나도 없으면 `answered: false`
- 공백을 뺀 10자 미만의 인용은 근거로 쓰지 않음
- `answer`의 금액(원)·비율(%) 숫자가 확인된 인용에 없으면 `answered: false` (쉼표와 만·천 단위는 값으로 비교, 시간은 확인하지 않음)
- 질문에 "노쇼"·"미이용"·"불참"이 있는데 확인된 인용에는 이 말이 하나도 없으면 `answered: false`
- 질문이나 확인된 인용에 "취소" 또는 "환불"이 있으면("직권취소"는 제외) 서버가 `answer` 끝에 안내문 기준과 앱 정책이 다름을 구분하는 문구를 붙임 (이 앱의 모의 예약은 이용 시작 1시간 전까지 취소, 유료 예약 전액 환불(모의))
- `HIDDEN` 시설은 404 `NOT_FOUND`
- 안내문이 없는 시설은 LLM을 호출하지 않고 `answered: false`
- `phone`은 시설 전화번호 하나(예: `02-000-0000`). 여러 개면 첫 번호, 번호가 없거나 가려진 값(`***`)이면 `null`
- LLM 호출 실패·시간 초과는 500 `INTERNAL_ERROR` (`answered: false`로 바꾸지 않음)

### POST /api/ai/chat — AI 대화 (선택 기능)

한 문장으로 빈자리 있는 시설을 찾거나 이용 규정을 묻는다. LLM은 **어떤 도구를 어떤 값으로 부를지만** 고르고, 화면에 띄우는 문구와 시설 정보는 서버가 만든다. LLM이 쓴 글을 그대로 내리지 않는다.

```json
// 요청
{
  "message": "12/24에 강남구 근처에서 테니스 치고 싶은데 가능한 곳 알려줘",
  "facilityId": null,
  "lat": null,
  "lng": null,
  "history": []
}
```

| 필드 | 필수 | 설명 |
| --- | --- | --- |
| `message` | O | 앞뒤 공백을 뺀 1~200자 |
| `facilityId` | — | 시설 페이지에서 연 대화면 그 시설. 시설 이름 없이 규정을 물으면 이 시설로 본다 |
| `lat`, `lng` | — | 내 위치. 지역을 말하지 않았을 때 거리 기준. 없으면 시설 검색과 같은 기본 좌표 |
| `history` | — | 직전 대화 최대 6개 `{ "role": "user" \| "assistant", "content": "…" }`, `content`는 500자 이하. "어느 구?"에 대한 답을 이어 받는 데 쓴다. 서버는 저장하지 않는다 |

```json
// 200 — 시설을 찾은 경우
{
  "type": "FACILITIES",
  "message": "가까운 3곳에 빈자리가 있어요",
  "search": { "date": "2026-12-24", "place": "강남구", "sport": "테니스장", "timeFrom": null, "timeTo": null },
  "items": [ { "facilityId": 25, "name": "서울숲 테니스장", "areaName": "성동구", "distanceKm": 5.5, "availableSlotCount": 12 } ],
  "facility": null,
  "rule": null,
  "choices": []
}
```

- `items[]`의 필드는 `GET /api/facilities`의 항목과 같다 (예시는 일부만 적음)
- `type`은 3가지. 쓰지 않는 값은 `null`, 목록은 빈 배열

| `type` | 언제 | 채우는 값 |
| --- | --- | --- |
| `FACILITIES` | 빈자리 있는 시설을 찾음 | `search`, `items` (가까운 순 최대 5곳) |
| `RULE` | 규정 질문 | `facility` `{ facilityId, name }`, `rule` (`rules/ask`의 200 응답과 같은 모양) |
| `NOTICE` | 안내하거나 되물을 때 | 필요하면 `choices` (누르면 그 문자열을 다음 `message`로 보냄), 검색했으면 `search` |

- 도구는 2개이고 한 요청에 하나만 실행한다
  - 시설 검색: 날짜·지역·종목·시간대. 조건 판정과 거리 계산은 `GET /api/facilities`(`available=true`, 거리순)와 같다
  - 이용 규정: `POST /api/facilities/{facilityId}/rules/ask`와 같은 처리(인용 확인 포함). LLM이 답을 다시 쓰지 않는다
- 날짜를 말하지 않으면 오늘. 오늘~+7일 밖이면 `NOTICE`
- 지역(구·동·역 이름)은 카카오 로컬 API로 좌표를 구한다. 행정구역 경계로 거르지 않고 그 좌표에서 가까운 순이다. 같은 이름의 동이 여러 구에 있으면 `NOTICE` + `choices`
- 규정 질문의 시설을 이름으로 찾지 못하면 `NOTICE`, 후보가 여럿이면 `choices`
- 결과가 없거나 지원하지 않는 요청이면 `NOTICE`
- 예약·대기·취소는 하지 않는다. 사용자가 시설 화면에서 직접 한다
- 로그인 필요. 비로그인 401 `UNAUTHORIZED`
- 입력 위반은 400 `INVALID_INPUT`, 없거나 `HIDDEN`인 `facilityId`는 404 `NOT_FOUND`
- LLM·카카오 호출 실패와 시간 초과는 500 `INTERNAL_ERROR`. 재시도하지 않는다
- 질문과 `history`는 LLM에, 지역 이름은 카카오에 전달된다. 서버는 질문·답·좌표를 저장하지 않고 로그에도 남기지 않는다
- 서버 환경 변수: `GMS_KEY`, `KAKAO_REST_KEY`

### POST /api/test/events/{eventId}/republish — 중복 수신 주입 (`test` profile) [제안]

- 이미 발행한 Outbox 이벤트를 같은 eventId로 한 번 더 발행. Inbox가 두 번째를 버리는지(중복 배정 0건) 확인용
- "발행 전 앱 다운"은 API가 아니라 Outbox 저장 직후 프로세스를 끄는 스크립트로 재현

## 10. 오류 코드

| 코드 | HTTP | 사용자 문구 | 주로 나오는 API |
| --- | --- | --- | --- |
| `UNAUTHORIZED` | 401 | 로그인이 필요해요 | 로그인이 필요한 모든 API |
| `LOGIN_FAILED` | 401 | 이메일 또는 비밀번호가 맞지 않아요. 다시 확인해 주세요 | 로그인 |
| `FORBIDDEN` | 403 | 내 예약만 볼 수 있어요 | 남의 예약·대기·알림 접근 |
| `NOT_FOUND` | 404 | 찾을 수 없어요 [명세서에 없던 것] | id로 조회하는 API, profile 밖 API |
| `INVALID_INPUT` | 400 | 필드별 문구 (예: 비밀번호가 서로 달라요) | 회원가입, 결제(키 재사용), 행동 로그 |
| `EMAIL_DUPLICATE` | 409 | 이미 가입된 이메일이에요. 로그인해 주세요 | 회원가입 |
| `SLOT_FULL` | 409 | 자리가 마감됐어요. 대기 등록할 수 있어요 | 임시 예약 |
| `DAILY_LIMIT_EXCEEDED` | 409 | 같은 날 예약은 1건만 할 수 있어요 | 임시 예약 |
| `SLOT_AVAILABLE` | 409 | 아직 자리가 있어요. 바로 예약할 수 있어요 | 대기 등록 |
| `WAITLIST_DUPLICATE` | 409 | 이미 대기 중인 시간이에요 | 대기 등록 |
| `WAITLIST_LIMIT_EXCEEDED` | 409 | 대기는 최대 3건까지 할 수 있어요 | 대기 등록 |
| `PAYMENT_IN_PROGRESS` | 409 | 결제 결과를 기다리고 있어요 | 결제, 포기 |
| `PAYMENT_EXPIRED` | 409 | 결제 기한이 지났어요. 자리와 오늘 예약 한도가 돌아왔어요 (승계: 결제 기한이 지났어요. 자리는 다음 순서로 넘어가요) | 결제 |
| `INVALID_STATE` | 409 | 이미 다음 대기자에게 넘어간 자리예요 (상황별 문구 ❓) | 결제, 포기, 취소, 대기 취소 |
| `CANCEL_DEADLINE_PASSED` | 409 | 이용 1시간 전부터는 취소할 수 없어요 | 확정 예약 취소 |
| `INTERNAL_ERROR` | 500 | 잠시 후 다시 시도해 주세요 [명세서에 없던 것] | 전체. 비즈니스 오류(4xx)와 따로 집계 |

## 11. 11/26 초안과 달라진 점

| 구분 | 11/26 초안 | V2 |
| --- | --- | --- |
| Base · 인증 | `/api/v1`, `X-User-Id` 헤더 | `/api`, 세션 쿠키 로그인 + 회원가입, 시연 계정 전환 |
| 임시 예약 | `POST /slots/{slotId}/reservations` | `POST /api/reservations { slotId }` |
| 결제 | `POST /payments`와 `Idempotency-Key` 헤더, 성공·실패 2가지 | `POST /api/reservations/{id}/payments { scenario, idempotencyKey }`, 승인·실패·응답 지연 3가지 + 자동 환불 |
| 취소 · 포기 | `cancel` 하나로 둘 다 처리 | 확정 취소 `cancel`(환불 포함), 임시 예약·배정 포기 `abandon` 분리 |
| 내 예약 · 대기 | `/reservations/me`, `/waitlist/me`, `/waitlist/{entryId}` | `/api/me/reservations`(예정·지난 탭, 상세, 홈 카드), `/api/me/waitlists`, `/api/waitlists/{id}` |
| 시설 | 목록, 슬롯 | 검색 조건·거리, 상세·시설 정보, 공간(`spaceId`) 선택, 즐겨찾기 |
| 신규 | — | 알림함 3개, 행동 로그, 랜딩 사전 등록, 지표, 서버 시각, AI Q&A(선택) |
| 오류 | 매진 `SLOT_UNAVAILABLE` | `SLOT_FULL` 포함 16종, 문구는 와이어프레임 그대로 |
| 응답 형식 | — | 성공·실패 모두 `ApiResponse<T> { code, message, data }` (2026-12-11) |
| 테스트 | `/test/faults`, `/test/consistency` | 결제 결과는 사용자가 결제창에서 직접 고르므로 장애 설정 API 불필요. 정합성 검사는 지표 API로 합침. 중복 수신 주입 API만 남김 |

## 12. 정할 것

- [x] 성공 응답 형식 → 성공·실패 모두 `ApiResponse<T> { code, message, data }`로 감싸고, 컨트롤러에서 `ApiResponse.ok(dto)`로 직접 생성 (2026-12-11 결정)
- [ ] 결제 응답 지연 polling 주기 2초, `DELAY` 응답 202 — 5번 [제안]
- [x] 무료 시설(`price = 0`) — 일반 예약은 결제 없이 즉시 확정하고 `expiresAt: null`. 무료 승계는 배정 뒤 10분 안에 "예약 확정"으로 수락해야 확정한다. 결제 기록은 만들지 않는다 (2026-12-22 사용자 결정, #136).
- [x] 무료 승계 수락 — `POST /api/reservations/{reservationId}/confirm`, 본문 없이 본인이 기한 안에 수락. 기존 오류 코드와 예약 응답 사용 (2026-12-22 결정, #136).
- [ ] 내 예약이 있는 슬롯에 대기 등록할 때 코드·문구 — 7번
- [ ] `INVALID_STATE` 상황별 문구 (지금은 승계 만료 문구 하나뿐)
- [ ] 위치 권한 거부 시 기본 좌표 (명세서 부록 E-3)
- [ ] 지연 결제 결과를 MQ 이벤트로 보낼지 (아키텍처 v2 결정 항목). 어느 쪽이든 API 모양은 같음
- [ ] [공유하기]용 비로그인 공유 링크가 필요한지 (필요하면 API 추가 + 보안 검토)
