package com.fairplay.event;

import com.fairplay.event.payload.EventPayload;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

/** Kafka 메시지 값(docs/events.md "메시지 형식")을 읽고, 처리에 필요한 값이 모두 있는지 확인한다. */
@Component
@RequiredArgsConstructor
class EventMessageParser {

  private final ObjectMapper objectMapper;
  private final ReservationEventHandlers handlers;

  ReceivedEvent parse(String value) throws UnreadableEventException {
    if (value == null) {
      throw new UnreadableEventException("message value is null");
    }
    try {
      EventMessage message = objectMapper.readValue(value, EventMessage.class);
      // 필드가 없는 JSON은 파싱 오류 없이 null이 되므로 직접 확인한다
      requirePresent(message, "message");
      requirePresent(message.eventId(), "eventId");
      requirePresent(message.eventType(), "eventType");
      requirePresent(message.slotId(), "slotId");
      EventPayload payload =
          objectMapper.treeToValue(
              message.payload(), handlers.get(message.eventType()).payloadType());
      requirePresent(payload, "payload");
      return new ReceivedEvent(message.eventId(), message.slotId(), payload);
    } catch (JsonProcessingException e) {
      // payload의 id가 없으면 record 생성자의 null 검사도 JsonProcessingException으로 감싸여 온다
      throw new UnreadableEventException(e.getOriginalMessage(), e);
    }
  }

  private static void requirePresent(Object value, String name) throws UnreadableEventException {
    if (value == null) {
      throw new UnreadableEventException(name + " is missing");
    }
  }
}
