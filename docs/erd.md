# ERD V2

> 기준: 요구사항 명세서 v2.1, 단일 앱 · 단일 스키마 구조 (2026-11-30 결정).
> **컬럼 타입·NULL·기본값·제약은 [`schema.sql`](./schema.sql)이 기준**이다. 이 문서는 구조, 상태 흐름, 제약을 둔 이유를 설명한다.
> 스키마를 바꾸려면 `schema.sql`과 이 문서를 먼저 고치고, 코드에는 Flyway 마이그레이션(`V2__xxx.sql`)으로 반영한다.
> 테이블별 상세 설명은 Notion 「ERD V2」 페이지에 있다.

## 공통 규칙

| 규칙 | 내용 |
| --- | --- |
| 공통 컬럼 | 모든 테이블에 `id`(BIGINT PK), `status`, `created_at`, `updated_at` (`DATETIME(6)`, DB 기본값·자동 갱신). JPA는 `BaseEntity`(id·created_at·updated_at) + 엔티티별 `status` enum |
| 상태값 | `VARCHAR(20)` + `CHECK` 제약. JPA `@Enumerated(EnumType.STRING)`과 글자까지 같게 |
| 시간 | `DATETIME(6)`, 앱·DB 타임존 `Asia/Seoul`. **결제 기한·만료 판정은 DB `NOW(6)` 하나로** |
| 삭제 | 물리 삭제 없음. 사용 중단은 `status`로 (`WITHDRAWN`, `HIDDEN`, `INACTIVE`, `DELETED`) |
| FK | 걸되 `ON DELETE CASCADE`는 쓰지 않음. `status_history`만 대상이 여러 테이블이라 FK 없음 |
| 이름 | snake_case, 테이블은 단수형 (`users`만 예약어 회피로 복수형) |

## ERD

```mermaid
erDiagram
    users ||--o{ reservation : "예약"
    users ||--o{ waitlist : "대기"
    users ||--o{ notification : "받음"
    users ||--o{ favorite : "즐겨찾기"
    users |o--o{ event_log : "행동"
    facility ||--|{ space : "예약 공간"
    facility ||--o{ favorite : ""
    space ||--o{ slot : "2시간 단위"
    slot ||--o{ reservation : ""
    slot ||--o{ waitlist : ""
    waitlist |o--o| reservation : "승계 예약"
    reservation ||--o{ payment : "결제 시도"
    reservation |o--o{ notification : "딥링크"
```

`outbox`, `inbox`, `status_history`는 다른 테이블과 FK 없이 id 값으로만 연결된다.

## 테이블 목록

| # | 테이블 | 도메인 패키지 | 역할 | status 값 | 핵심 제약 |
| --- | --- | --- | --- | --- | --- |
| 1 | `users` | user | 이메일 회원, 시연 계정 | ACTIVE · WITHDRAWN | UK(email). 한도 검사 때 이 행을 `FOR UPDATE` |
| 2 | `facility` | facility | 시설 (공공데이터의 장소 단위) | ACTIVE · HIDDEN | UK(source_key) |
| 3 | `space` | facility | 예약 공간 — 코트·구장 등 | ACTIVE · INACTIVE | UK(facility_id, space_no) |
| 4 | `slot` | slot | 공간 × 2시간 예약 단위 | ACTIVE · INACTIVE | UK(space_id, start_at), CHECK(remaining ≥ 0, pending ≥ 0, remaining + pending ≤ capacity) |
| 5 | `reservation` | reservation | 선착순·승계 예약 | HELD · CONFIRMED · CANCELLED · EXPIRED | **UK(user_id, slot_id, active_flag)**, UK(waitlist_id), CHECK(SUCCESSION ⇔ waitlist_id) |
| 6 | `payment` | payment | 결제 시도 (예약 1건에 N건) | REQUESTED · PENDING · APPROVED · FAILED · REFUNDED | UK(idempotency_key), **UK(reservation_id, pending_flag)**, **UK(reservation_id, approved_flag)** |
| 7 | `waitlist` | waitlist | 대기 (순번은 계산) | WAITING · OFFERED · ASSIGNED · OFFER_EXPIRED · SKIPPED_LIMIT · CANCELLED | **UK(user_id, slot_id, active_flag)** |
| 8 | `notification` | notification | 알림함 4종 | UNREAD · READ | — |
| 9 | `favorite` | favorite | 즐겨찾기 (Should) | ACTIVE · INACTIVE | UK(user_id, facility_id) |
| 10 | `outbox` | event | Transactional Outbox | PENDING · PUBLISHED | UK(event_id) |
| 11 | `inbox` | event | 중복 수신 차단 | PROCESSED | UK(consumer_group, event_id) |
| 12 | `status_history` | (공통) | 상태 전이 이력 | RECORDED | — |
| 13 | `event_log` | metric | 행동 로그 (앱 + 랜딩) | RECORDED | — |
| 14 | `landing_signup` | metric | 랜딩 사전 등록 | SUBSCRIBED · DELETED | UK(email) |

## 상태 흐름

```
Reservation
HELD ──유료 결제 승인 / 무료 승계 수락──▶ CONFIRMED ──취소──▶ CANCELLED (+ 유료 결제 REFUNDED)
  └──기한 만료(TIMEOUT) / 포기(ABANDONED)──▶ EXPIRED

Payment
REQUESTED ──승인──▶ APPROVED ──예약 취소──▶ REFUNDED
          ──실패──▶ FAILED                  (예약은 HELD 유지)
          ──지연──▶ PENDING ──승인 도착──▶ APPROVED (예약이 아직 HELD면)
                                       └──▶ REFUNDED (예약이 이미 EXPIRED면, LATE_APPROVAL)

Waitlist
WAITING ──앞사람 취소 & 1순위──▶ OFFERED ──유료 결제 / 무료 수락──▶ ASSIGNED
   │                                  └──기한 만료 / 포기──▶ OFFER_EXPIRED → 다음 순번 배정
   ├──1순위인데 같은 날 예약 있음──▶ SKIPPED_LIMIT
   └──사용자 취소──▶ CANCELLED

Slot 카운터 (상태값이 아니라 숫자로 관리)
임시 예약: remaining - 1 / 일반 예약 만료·포기: remaining + 1
확정 취소, 승계 예약 만료·포기: pending_assignment + 1 / 1순위 배정: pending_assignment - 1
대기자 없음: pending_assignment - 1, remaining + 1
```

## 꼭 지켜야 하는 식 (불변식)

- 무료 일반 예약은 결제 없이 CONFIRMED로 생성하고 `expires_at = NULL`로 둔다. 모든 HELD는 결제 또는 무료 승계 수락 기한을 반드시 가진다.
- 무료 승계는 OFFERED·SUCCESSION HELD로 배정하며 DB 시각 기준 10분 안에 본인이 수락해야 확정된다. 수락 후 기한은 기록으로 유지하고 만료 처리는 HELD만 대상으로 한다. 무료 예약의 payment 행은 생성하지 않는다.

- **정원 = 남은 자리 + 승계 대기 자리 + 진행 중 예약(HELD·CONFIRMED) 수** — `capacity = remaining + pending_assignment + active`
- 한 사람의 같은 날 진행 중 예약은 1건 이하
- 대기 1건당 승계 예약은 1건 이하, 예약 1건당 승인 결제는 1건 이하

## 주요 쿼리 패턴

| 기능 | 쿼리 | 인덱스 |
| --- | --- | --- |
| HOLD 생성 | `UPDATE slot SET remaining = remaining - 1 WHERE id = ? AND remaining > 0` → 1행이면 reservation insert | PK |
| 결제 승인 | `UPDATE reservation SET status='CONFIRMED' WHERE id=? AND status='HELD' AND expires_at > NOW(6)` | PK |
| 1인 한도 | `SELECT … FROM users WHERE id = ? FOR UPDATE` 후 `reservation JOIN slot WHERE user_id = ? AND status IN (HELD, CONFIRMED) AND slot_date = ?` | idx_reservation_user, idx_slot_date |
| 만료 Scheduler (5초) | `WHERE status = 'HELD' AND expires_at <= NOW(6)` | idx_reservation_expiry |
| 지연 결제 응답 | `payment WHERE status = 'PENDING' AND pg_respond_at <= NOW(6)` | idx_payment_delay |
| 1순위 찾기 | `waitlist WHERE slot_id = ? AND status = 'WAITING' ORDER BY created_at, id LIMIT 1 FOR UPDATE` | idx_waitlist_queue |
| 내 순번 | 같은 슬롯 WAITING 중 `(created_at, id) < 내 것` 개수 + 1 | idx_waitlist_queue |
| Outbox Poller (1초) | `outbox WHERE status = 'PENDING' ORDER BY id LIMIT 100` | idx_outbox_poll |
| 알림 polling (10초) | `notification WHERE user_id = ? AND created_at > ?` / 안 읽음 수 | idx_notification_user_time, idx_notification_user_status |
| 슬롯 목록 | `slot WHERE space_id = ? AND start_at >= ? AND start_at < ? + 1일` | uk_slot_space_start |
| 거리순 검색 | `ST_Distance_Sphere(POINT(lng, lat), POINT(?, ?))` | 없음 (시설 수가 적어 전체 계산) |

## 데이터 정합성 검사 쿼리 (항상 0행이어야 함)

통합 테스트와 지표 API(`GET /api/admin/metrics`)에서 그대로 쓴다.

```sql
-- ① 슬롯 자리 수: 정원 = 남은 자리 + 승계 대기 자리 + 진행 중 예약
SELECT s.id, s.capacity, s.remaining, s.pending_assignment, COUNT(r.id) AS active FROM slot s
LEFT JOIN reservation r ON r.slot_id = s.id AND r.status IN ('HELD','CONFIRMED')
GROUP BY s.id HAVING s.capacity <> s.remaining + s.pending_assignment + COUNT(r.id);

-- ② 한 사람이 같은 날 진행 중 예약을 2건 이상 갖고 있지 않음
SELECT r.user_id, s.slot_date FROM reservation r JOIN slot s ON s.id = r.slot_id
WHERE r.status IN ('HELD','CONFIRMED') GROUP BY r.user_id, s.slot_date HAVING COUNT(*) > 1;

-- ③ 자리 배정된 대기 수 = 승계 임시 예약 수 (중복 승계 없음)
SELECT w.slot_id FROM waitlist w WHERE w.status = 'OFFERED' GROUP BY w.slot_id
HAVING COUNT(*) <> (SELECT COUNT(*) FROM reservation r WHERE r.slot_id = w.slot_id AND r.type = 'SUCCESSION' AND r.status = 'HELD');

-- ④ 발행한 이벤트가 1분 넘게 처리되지 않은 것 없음 (유실 없음)
SELECT o.event_id FROM outbox o LEFT JOIN inbox i ON i.event_id = o.event_id
WHERE i.id IS NULL AND o.created_at < NOW(6) - INTERVAL 1 MINUTE;

-- ⑤ 결제 기한이 1분 넘게 지났는데 아직 임시 예약인 것 없음 (만료 처리 멈춤 없음)
SELECT id FROM reservation WHERE status = 'HELD' AND expires_at < NOW(6) - INTERVAL 1 MINUTE;

-- ⑥ 취소된 자리가 1분 넘게 아무에게도 배정되지 않은 슬롯 없음 (승계 멈춤 없음)
SELECT s.id FROM slot s WHERE s.pending_assignment > 0 AND s.updated_at < NOW(6) - INTERVAL 1 MINUTE
AND NOT EXISTS (SELECT 1 FROM waitlist w WHERE w.slot_id = s.id AND w.status = 'OFFERED');
```

## 설계 결정 요약

자세한 배경은 Notion 기술 기록 DB에 있다.

| # | 결정 | 이유 |
| --- | --- | --- |
| E1 | 스키마 1개, 테이블 14개, FK 사용 | 단일 앱. 승계 처리를 한 로컬 트랜잭션으로 묶을 수 있음 |
| E2 | 모든 테이블에 `status`, `created_at`, `updated_at` | 물리 삭제 대신 상태로 사용 중단, 생성·변경 시각 추적 |
| E3 | 시설 = 장소명 + 좌표, 원본 서비스 ID는 공간에 평일·주말 2개 | 원본 1줄 = "공간 × 평일/주말" 예약 서비스 |
| E4 | 종목(`sport`)은 시설이 아니라 공간에 | 한 장소에 종목이 여러 개일 수 있음 |
| E5 | 주소·면적·수용 인원 컬럼 없음, 파싱 결과는 `info_json` | 원본 데이터에 없는 항목, 안내문 항목이 시설마다 다름 |
| E6 | 예약 가능 시간의 기준은 `slot` 행 | 운영 시간이 서비스(공간 × 평일/주말)마다 다를 수 있음 |
| E7 | 슬롯은 정원 카운터 + CHECK 제약, "마감"은 `remaining = 0` | 음수·초과를 DB가 막음. 취소분은 승계 전까지 pending에 보류 |
| E8 | "활성 건만 1개" 제약은 생성 컬럼 `active_flag` + UNIQUE | MySQL에 부분 유니크 인덱스가 없음. 끝난 건은 NULL이라 제약에서 빠짐 |
| E9 | 1인 한도·대기 3건은 카운트 컬럼 없이 `users` 행 `FOR UPDATE` 후 조회 | "예약은 없는데 한도만 소진" 불일치를 원천 차단 |
| E10 | 대기 순번은 저장하지 않고 `(created_at, id)`로 계산 | 앞사람이 빠져도 다른 행을 고칠 필요 없음 |
| E11 | 결제는 시도 단위 행, 지연 응답 예정 시각 `pg_respond_at` 저장 | 앱 재시작에도 지연 승인이 사라지지 않음 |
| E12 | 알림은 생성 시점 문구(title, body)를 저장 | 이후 정보가 바뀌어도 기록 유지 |
| E13 | outbox·inbox는 eventId(UUID) 기준 | insert 성공 = 처음 받은 이벤트 |
| E14 | 상태값은 VARCHAR + CHECK, 시간은 DATETIME(6) + DB NOW(6) | JPA enum과 일치, 경합 판정 기준 시각을 하나로 |
| E15 | 랜딩 사전 등록은 `landing_signup`, 클릭은 `event_log` 재사용 | 이메일 UNIQUE·삭제 관리 필요 |
| E16 | 예약 번호 `FP-MMDD-NNNN`은 앱에서 생성, 충돌 시 재시도 | id와 분리해 노출 순서를 감춤 |
| E17 | 예약 공간 테이블 이름은 `space` (화면 문구는 "코트") | 축구장·야구장·다목적구장도 있음 |
