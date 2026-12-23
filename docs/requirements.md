# 요구사항 요약 (v2.1)

> 원본: Notion 「요구사항 명세서 v2.1」 (2026-12-07). 화면 문구·버튼·필터는 Figma Design 페이지가 기준이다.
> 이 문서는 개발 중 자주 보는 부분(범위, 정책값, 상태, 기능 목록, 비기능)만 옮겼다. **기능별 상세 동작과 화면 문구는 이슈 본문에 옮겨 적는다.**
> 이 문서와 원본이 다르면 이 문서를 따르고, 원본은 PR이 merge된 뒤 맞춘다.

## 1. 목적과 범위

공공 체육시설 예약에서 생기는 두 가지 손실을 없앤다.

1. 결제 실패 한 번에 잡은 자리가 사라지고 1인 한도까지 소진되는 문제 → **HOLD 임시 예약** (F1, F2)
2. 취소된 자리가 아무에게도 전달되지 않는 문제 → **대기 1순위 자동 승계** (Outbox → Kafka → Inbox) (F3, F4)

정합성 목표: 자리·한도 불일치 0건, 중복·누락 배정 0건, 늦은 결제 이중 확정 0건.

| 구분 | 내용 |
| --- | --- |
| Must | 회원가입·로그인, 홈, 시설 검색(목록), 시설 상세·슬롯, HOLD + 타이머(F1), 테스트 결제창·재결제·만료 복원·늦은 결제 자동 환불(F2), 대기 등록·순번(F3), 취소 → 1순위 자동 승계 + 알림함(F4), 내 예약 상태(F5), 측정용 로그, 장애 주입 |
| Should (D5 컷 라인 통과 시) | 검색 지도, 검색 필터(빈자리만·시간대·거리)와 거리순, 즐겨찾기, 비관적 락 vs 조건부 UPDATE 동시 1,000건 비교 |
| 선택 | 이용 규정 AI Q&A, AI 대화로 시설 찾기, 소셜 로그인 |
| 제외 | 실결제·실환불, 푸시·SMS·이메일 발송, 가상 대기열, 본인인증·비밀번호 찾기, 멀티 앱 배포 |

## 2. 기술 스택 (2026-12-11 확정)

| 항목 | 내용 |
| --- | --- |
| 백엔드 | Java 21, Spring Boot 3.5, Spring Data JPA, Spring Scheduler, Spring Kafka, Spring Security(세션 로그인, BCrypt), Flyway |
| 데이터 · 메시징 | MySQL 8, Apache Kafka 단일 브로커(KRaft), Docker Compose |
| 프론트엔드 | Vue 3 + TypeScript + Vite, Pinia, Vue Router, Tailwind CSS |
| 테스트 | JUnit 5, Testcontainers(MySQL·Kafka), k6(Should) |
| CI | GitHub Actions |
| 시설 데이터 | 서울 열린데이터광장 OA-2266 `ListPublicReservationSport` 단일 소스. 1회 수집 → 저장소 커밋 → seed 변환 (실시간 연동 안 함) |

## 3. 정책값

| 항목 | 값 |
| --- | --- |
| 선착순 HOLD 결제 기한 | 10분 (`demo` profile 1분) — `fairplay.hold.minutes` |
| 승계 HOLD 결제·수락 기한 | 10분 (`demo` profile 1분) — `fairplay.succession.hold-minutes`. 유료는 결제, 무료는 "예약 확정"으로 수락 |
| 1인 한도 | 같은 날 활성 예약(HELD + CONFIRMED) 1건 |
| 대기 순번 기준 | 등록 시각순 (같으면 waitlist id순) |
| 1인 동시 대기 | 슬롯당 1건, 전체 3건 |
| 예약 취소 가능 기한 | 이용 시작 1시간 전까지, 기한 내 취소는 전액 환불(모의) |
| 이용료 | 시설 안내문(`DTLCONT`)의 1시간 요금 × 2 (슬롯 2시간). 야간 할증 없음 |
| 무료 시설 예약 | `price = 0`은 "예약 확정" 버튼으로 결제 화면·결제 단계 없이 확정 결과로 이동 |
| 무료 일반 예약 기한 | 즉시 확정하며 `expires_at`은 NULL 허용 |
| 슬롯 정원 | 기본 1 (코트 단위 대관). 동시성 비교용 seed 슬롯만 10 |
| 만료 Scheduler 주기 | 5초 |
| 결제 응답 지연 시간 | 30초 (`demo` profile 70초 = 선착순 HOLD 1분 + 10초라 응답 지연이 늦은 결제 자동 환불로 끝남) — `fairplay.payment.delay-seconds` |
| Outbox Poller 주기 | 1초 |
| 프론트 polling 주기 | 알림함·대기 순번·홈 카드 10초, 결제 지연 확인 2초 |
| 비밀번호 규칙 | 8자 이상, 영문+숫자 |

## 4. 상태 정의

상태 흐름 그림은 [`erd.md`](./erd.md#상태-흐름)에 있다.

- 취소된 자리는 바로 `remaining`에 더하지 않고 `pending_assignment`로 보류한다. 승계 처리 전에 다른 사람이 선착순으로 가져가는 것을 막기 위해서다.
- 결제 승인과 예약 확정은 같은 트랜잭션에서 `WHERE status='HELD' AND expires_at > NOW(6)` 조건부 UPDATE로 판정한다. 바뀐 행이 0이면 승인을 환불로 돌린다.
- 모의 환불은 단계 없이 바로 `REFUNDED`다.
- 화면 배지는 4종(결제 대기 / 확정 / 취소 / 만료)뿐이다. 결제 `PENDING`인 예약도 예약 상태는 HELD라서 "결제 대기"로 보인다.
- 무료 일반 예약은 바로 CONFIRMED로 생성하며 결제 기록을 만들지 않는다. 무료 승계는 OFFERED·SUCCESSION HELD로 자리를 보류하고 10분 안에 본인이 "예약 확정"을 눌러야 CONFIRMED·ASSIGNED로 바뀐다. 무료 HELD는 "수락 대기"로 표시하며, 미수락 만료·포기는 기존 승계 흐름으로 다음 순번에 넘긴다.

## 5. 기능 목록

담당 A = 백엔드 숙련, B·C = 백엔드 입문 (담당은 이슈에서 확정). API 상세는 [`api-spec.md`](./api-spec.md).

| 섹션 | 기능 | 우선순위 | 담당 | 주요 API | 화면 |
| --- | --- | --- | --- | --- | --- |
| 2-1 | 이메일 회원가입·로그인, 로그인 필요 화면 보호, 시연 계정 진입·전환, 내 정보, 로그아웃 | 상 | B | `/api/auth/*`, `/api/me`, `/api/demo/*` | AUTH, ACCOUNT |
| 2-2 | 서버 시각, 표준 오류 포맷, 탭바·헤더, 상태값 비노출, 남은 시간 표기 | 상 | A·C | `/api/time` | 전 화면 |
| 2-3 | 홈(결제 필요 카드·종목 칩·즐겨찾기), 시설 검색, 시설 상세·슬롯 탭·시설 정보 탭 | 상 (지도·필터·즐겨찾기 하) | B, 화면 C | `/api/facilities*`, `/api/me/reservations/active` | HOME, SEARCH, FACILITY |
| 2-4 | 선착순 HOLD(조건부 UPDATE), 마감 시 대기 안내, 1인 한도, 중복 클릭 멱등, 타이머, 임시 예약 포기 | 상 | A | `POST /api/reservations`, `/abandon` | FACILITY-d·e, PAY-a·i |
| 2-5 | 테스트 결제창, 승인·실패·응답 지연, 재결제, 늦은 결제 자동 환불, 만료 Scheduler, 결제-만료 경합 | 상 | A, 화면 C | `/api/reservations/{id}/payments`, `/api/payments/{id}` | PAY-b~f |
| 2-6 | 내 예약 예정·지난 탭, 확정 상세, 확정 예약 취소(+ 환불, Outbox), 취소 마감, 상태 이력 | 상 | B API, C 화면 | `/api/me/reservations*`, `/cancel` | RESV |
| 2-7 | 대기 등록·제한, 대기 현황·순번, 자리 배정됨, 대기 취소 | 상 | B | `/api/slots/{id}/waitlist`, `/api/me/waitlists`, `/api/waitlists/{id}` | FACILITY-f·g, WAIT |
| 2-8 | Outbox Polling 발행, Inbox 멱등, 1순위 배정, 만료 시 다음 순번, 대기자 없음 개방, 발행 전 다운 복구 | 상 | A (서비스 로직 일부 B) | — (이벤트, [`events.md`](./events.md)) | HOME-c, WAIT-b, PAY-g·h |
| 2-9 | 알림 저장(4종), 목록·안 읽음 배지, 결제 화면 딥링크, 읽음 처리 | 상 (읽음 하) | B API, C 화면 | `/api/me/notifications`, `/read`, `/read-all` | NOTI |
| 2-10 | 이용 규정 AI Q&A (선택) | 하 | 미정 | `/api/facilities/{id}/rules/ask` | AI |
| 2-10-1 | AI 대화: 날짜·지역(구·동·역)·종목으로 빈자리 시설 찾기, 이용 규정 확인. 하단 탭 "AI 추천"과 시설 상세에서 연다. 예약은 하지 않는다 (선택) | 하 | 미정 | `/api/ai/chat` | AI |
| 2-11 | 행동 로그, 지표 API, 시연 모드, seed 데이터, 장애 주입, 동시성 비교(Should) | 상 (비교 하) | A·C, seed B | `/api/events`, `/api/admin/metrics`, `/api/test/*` | — |
| 2-12 | 랜딩 사전 등록, 전환 이벤트 기록 | 상 | C | `/api/landing/signups` | LP-01 |

## 6. 비기능 요구사항

**성능 (로컬 기준)**
- 조회 API p95 300ms 이내, HOLD 생성·결제 요청 p95 500ms 이내, 화면 첫 로딩 3초 이내
- 취소 → 대기 1순위 배정 완료까지 p95 5초 이내
- 버튼 요청은 응답 전까지 버튼 비활성화 + 로딩 표시

**정합성 · 신뢰성 (FairPlay 핵심)**
- 어떤 시점에도 `capacity = remaining + pending_assignment + 활성 예약 수` → 통합 테스트와 지표 API로 상시 검증
- 결제 실패·만료 혼합 100회에서 자리·한도 불일치 0건
- 응답 지연 결제 100회에서 이중 확정 0건, 환불 누락 0건
- 같은 멱등 키의 결제 요청은 몇 번 와도 결제 시도 1건
- 장애 주입(중복 수신, 발행 전 다운)에서 중복 배정 0건, 누락 배정 0건
- 상태 변경은 모두 `WHERE status = 기대 상태` 조건부 UPDATE
- 상태 변경 + 이력 + Outbox(또는 알림)는 같은 트랜잭션에서 커밋 (외부 호출을 트랜잭션 안에 두지 않음)
- 비동기 결과(승계 배정)는 화면에서 완료형으로 단정하지 않음 ("넘어가요")

**보안**
- 비밀번호는 BCrypt 해시, 평문 로그 금지. 로그인 실패 시 이메일 존재 여부를 드러내지 않음 (코드·문구 하나, 입력 칸 오류 표시 없음)
- 자기 예약·대기·알림·즐겨찾기만 조회·변경 (세션 userId와 소유자 비교, 위반 시 403)
- 세션 쿠키 `HttpOnly`·`SameSite=Lax`. 상태 변경 API는 POST/PUT/PATCH/DELETE만
- 시연 계정은 `demo`, 장애 주입·지표는 `test`/`demo` profile에서만
- 위치 좌표는 검색 요청에만 쓰고 저장하지 않음. 비밀값은 환경 변수로만

**화면**
- 360px 모바일 기준, 발표 화면에서는 모바일 폭으로 가운데 정렬. 랜딩은 360~1440px
- 디자인 토큰은 Figma 변수 → `var(--fp-*)`. 서체 Pretendard, 브랜드 컬러 Indigo 500 `#5B4FE0`
- 타이머·polling은 백그라운드 탭에서 돌아오면 서버 상태를 즉시 다시 조회

**관측**
- 요청·이벤트 로그에 `reservationId`, `paymentId`, `eventId`를 남김
- Actuator health, Kafka consumer lag 확인 방법을 README에 정리

## 7. 화면 목록 (Figma Design)

기준 시안은 [FairPlay Design System의 `Design` 페이지](https://www.figma.com/design/Vs36TMEXCffamMMP5NthPa?node-id=103-1406)다.

- 화면 ID의 글자(예: `PAY-c`)는 이슈가 참조하므로 바꾸거나 다른 상태에 다시 쓰지 않는다. Design에서 글자 없이 "·"로 적힌 프레임(예: "PAY · 응답 지연")도 아래 표의 글자로 부른다.
- 시안의 "정책 확정 전", "선택 기능" 태그는 시안용 메모다. 화면에 넣지 않는다.
- 시안이 `docs/api-spec.md`와 다르면 명세를 따른다. 예: 시설 상세의 남은 자리 숫자는 표시하지 않는다.

| 화면 ID | 화면 | 상태 프레임 |
| --- | --- | --- |
| AUTH | 로그인 · 회원가입 | a 로그인 (시연 계정 선택 포함) / b 회원가입 / c 로그인 실패 / d 가입 입력 오류 |
| HOME | 홈 | a 결제 대기 카드 / b 카드 없음 / c 대기 자리 배정됨 |
| SEARCH | 시설 검색 | a 검색 입력 / b 결과 지도 + 시트 / c 목록 펼침 / d 결과 없음 |
| FACILITY | 시설 상세 | a 시설 상세 + 슬롯 (쓰지 않음, b가 기준) / b 슬롯 탭 / c 시설 정보 탭 / d 선착순에서 밀림 / e 같은 날 2건째 / f 대기 등록 완료 / g 대기 3건 초과 |
| AI | AI 물어보기 · AI 추천 (선택) | a 답변 + 근거 / b 근거 못 찾음 / c AI 추천 첫 화면 / d 시설 추천 결과 / e 되묻기·안내 |
| PAY | 결제 | a 기본 / b 테스트 결제창 (승인·실패·응답 지연 선택) / c 응답 지연 / d 실패(자리 유지) / e 기한 만료 / f 늦은 결제 자동 환불 / g 승계로 진입 / h 승계 기한 초과 / i 예약 포기 확인 |
| RESV | 내 예약 | a 예정 / b 지난 / c 확정 상세 / d 취소 확인 / e 취소 완료(대기 1순위에게) / f 빈 상태 / g 취소 마감 / h 취소 완료(대기자 없음) |
| WAIT | 대기 현황 | a 대기 중 / b 자리 배정됨 / c 대기 취소 확인 / d 빈 상태 |
| NOTI | 알림함 | a 목록 / b 지난 알림 열기 / c 빈 상태 |
| ACCOUNT | 내 정보 | a 내 정보 / b 로그아웃 확인 |
| LP-01 | 수요 검증 랜딩 | a 랜딩 전체 / b 신청 완료 |

## 8. 아직 정하지 않은 것

- 지연 결제 결과를 Kafka 이벤트로 보낼지, 앱 내부 처리기로 둘지
- 지도 SDK(Kakao/Naver)와 위치 권한 거부 시 기본 좌표
- 실제 안내문의 취소 기한("사용 1일 전까지")과 앱 정책("이용 1시간 전")이 다른 문제
- AI 선택 기능 진행 여부와 담당
- [공유하기]에 로그인 없이 보는 공유 링크가 필요한지
