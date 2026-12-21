package com.fairplay.event.domain;

/**
 * outbox.event_type이자 Kafka 메시지의 eventType. docs/schema.sql ck_outbox_type 값과 글자까지 같아야 해서 상수 이름을 대문자로
 * 쓰지 않는다.
 *
 * <p>새 타입은 docs/events.md와 CHECK 제약을 고친 PR이 merge된 뒤에 추가한다.
 */
public enum EventType {
  ReservationCancelled,
  OfferExpired
}
