# 이벤트 명세

> 기준: 요구사항 명세서 v2.1 2-8·부록 C, ERD V2 (`outbox`, `inbox`).
> 새 이벤트 타입은 **이 문서와 `outbox`의 CHECK 제약을 먼저 고친 PR이 merge된 뒤에** 코드에 추가한다.

## 전체 흐름

```
[상태 변경 트랜잭션]                         [OutboxPoller, 1초]        [Kafka]                 [Consumer 트랜잭션]
 예약 CANCELLED / 승계 HELD 만료·포기   →    PENDING을 id순 발행   →   reservation-events  →   inbox insert (중복이면 종료)
 + outbox insert (PENDING)                   성공 시 PUBLISHED          key = slotId            + 1순위 OFFERED + 승계 HELD 생성
 + status_history                                                                               + pending_assignment - 1
                                                                                                + 알림 + status_history
```

- 발행은 **최소 1회**(at-least-once)다. 같은 이벤트가 두 번 올 수 있고, 중복은 Inbox가 막는다.
- Service에서 `KafkaTemplate`을 직접 부르지 않는다. Kafka로 보내는 코드는 `OutboxPoller` 한 곳뿐이다.
- 메시지 키가 `slotId`라서 같은 슬롯의 이벤트는 같은 파티션에서 순서대로 처리된다.

## 토픽

| 토픽 | 파티션 | 키 | 컨슈머 그룹 | 비고 |
| --- | --- | --- | --- | --- |
| `reservation-events` | 3 | `slotId` | `succession` | 승계 처리. 이름은 `fairplay.kafka.topic` 설정값 |

## 이벤트 타입

| 타입 | 발행 시점 (같은 트랜잭션) | 소비 결과 | 관련 요구사항 |
| --- | --- | --- | --- |
| `ReservationCancelled` | 확정 예약 취소: 예약 `CANCELLED` + 유료 결제 `REFUNDED`(무료는 결제·환불 기록 없음) + `slot.pending_assignment + 1` | 1순위 `WAITING` → `OFFERED`, `SUCCESSION` 타입 `HELD` 예약 생성, `pending_assignment - 1`, 배정받은 사람에게 `OFFERED`·취소한 사람에게 `HANDED_OVER` 알림. 대기자가 없으면 `remaining + 1` (WaitlistExhausted), `HANDED_OVER` 알림 없음 | 2-6 확정 예약 취소, 2-8 |
| `OfferExpired` | 승계 `HELD` 만료·배정 포기: 예약 `EXPIRED` + 대기 `OFFER_EXPIRED` + `slot.pending_assignment + 1` | 다음 `WAITING`에게 위와 같은 배정 (`HANDED_OVER` 알림은 없음). 없으면 `remaining + 1` | 2-5 만료 Scheduler, 2-8 |

- `WaitlistExhausted`는 Kafka로 보내지 않는다. Consumer가 배정할 대기자가 없을 때 `status_history.reason = WAITLIST_EXHAUSTED`로 기록하고 슬롯을 개방한다.
- 1순위가 같은 날 다른 활성 예약을 갖고 있으면 그 대기를 `SKIPPED_LIMIT`로 넘기고 다음 순번을 본다.
- 무료 시설도 OFFERED·SUCCESSION HELD로 배정하고 수락 기한을 DB `NOW(6)`부터 10분으로 둔다. 배정 즉시 확정하지 않으며 본인이 "예약 확정"을 누르면 조건부 UPDATE로 CONFIRMED·ASSIGNED로 전이하고 이력을 함께 남긴다. payment 행은 만들지 않는다.
- 무료 승계의 미수락 만료·포기는 기존 OfferExpired로 다음 순번에 넘긴다. 이벤트 타입·payload는 바꾸지 않는다. OFFERED 알림은 "10분 안에 예약을 확정하세요"로 안내한다.
- 지연 결제 결과(`PaymentApproved`)를 이벤트로 보낼지는 정하지 않았다 (요구사항 부록 E-4). 정해지기 전까지 앱 내부 처리기로 다룬다.

## 메시지 형식

Kafka 메시지 값(JSON). `outbox.payload`에는 아래 `payload` 부분만 저장한다.

```json
{
  "eventId": "0b8f6d2e-3c1a-4f7e-9a51-2e0b7d3f9c10",
  "eventType": "ReservationCancelled",
  "slotId": 508,
  "occurredAt": "2026-12-05T18:16:30.120+09:00",
  "payload": { "reservationId": 9001 }
}
```

| 타입 | payload |
| --- | --- |
| `ReservationCancelled` | `{ "reservationId": 9001 }` |
| `OfferExpired` | `{ "reservationId": 9002, "waitlistId": 78 }` |

- payload에는 대상 id만 담는다. 처리에 필요한 나머지 값은 Consumer가 DB에서 다시 읽는다 (이벤트 시점 값과 DB 값이 달라 생기는 문제를 피하기 위함).
- `eventId`는 UUID. `outbox.event_id`와 `inbox.event_id`가 같은 값이다.

## 장애 대응

| 상황 | 결과 | 확인 방법 |
| --- | --- | --- |
| 같은 이벤트가 두 번 수신됨 | `inbox (consumer_group, event_id)` UNIQUE 위반 → 처리 없이 커밋. 중복 배정 0건 | `POST /api/test/events/{eventId}/republish` (`test` profile) |
| outbox 저장 후 발행 전에 앱이 죽음 | 재시작 후 Poller가 `PENDING`을 다시 발행. 누락 배정 0건 | outbox 저장 직후 프로세스를 끄는 스크립트 |
| Kafka 발행 실패 | `attempt_count + 1`, `last_error` 기록, 다음 주기에 재시도 | Kafka 컨테이너 중지 후 재시작 |
| Consumer 처리 중 예외 | 트랜잭션 롤백(inbox insert 포함) → 재전달 시 다시 처리 | 통합 테스트 |

정합성 검사 쿼리 ④(발행했는데 1분 넘게 처리되지 않은 이벤트 0건)는 `docs/erd.md`에 있다.
