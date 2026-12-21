package com.fairplay.event;

import com.fairplay.event.domain.EventType;
import com.fairplay.event.domain.OutboxEvent;
import com.fairplay.global.config.ClockConfig;
import com.fasterxml.jackson.annotation.JsonFormat;
import com.fasterxml.jackson.databind.JsonNode;
import java.time.OffsetDateTime;
import java.util.UUID;

/** Kafka 메시지 값. docs/events.md "메시지 형식"과 같다. */
public record EventMessage(
    UUID eventId,
    EventType eventType,
    Long slotId,
    @JsonFormat(
            shape = JsonFormat.Shape.STRING,
            pattern = "yyyy-MM-dd'T'HH:mm:ss.SSSXXX",
            timezone = "Asia/Seoul")
        OffsetDateTime occurredAt,
    JsonNode payload) {

  /** payload는 outbox.payload를 파싱한 JSON 객체다. occurredAt은 DB의 서울 현지 시각에 +09:00 오프셋을 붙인다. */
  static EventMessage of(OutboxEvent event, JsonNode payload) {
    return new EventMessage(
        event.getEventId(),
        event.getEventType(),
        event.getSlotId(),
        event.getOccurredAt().atZone(ClockConfig.SEOUL).toOffsetDateTime(),
        payload);
  }
}
