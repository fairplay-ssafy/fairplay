package com.fairplay.event;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fairplay.event.domain.EventType;
import com.fairplay.event.payload.OfferExpiredPayload;
import com.fairplay.event.payload.ReservationCancelledPayload;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.http.converter.json.Jackson2ObjectMapperBuilder;

class EventMessageParserTest {

  private static final UUID EVENT_ID = UUID.fromString("0b8f6d2e-3c1a-4f7e-9a51-2e0b7d3f9c10");

  /** 앱의 ObjectMapper와 같은 설정이다 (Spring 기본값 + spring.jackson.time-zone). */
  private final ObjectMapper objectMapper =
      Jackson2ObjectMapperBuilder.json().timeZone("Asia/Seoul").build();

  private final EventMessageParser parser =
      new EventMessageParser(
          objectMapper,
          new ReservationEventHandlers(
              List.of(
                  new RecordingEventHandler<>(
                      EventType.ReservationCancelled, ReservationCancelledPayload.class),
                  new RecordingEventHandler<>(EventType.OfferExpired, OfferExpiredPayload.class))));

  @Test
  @DisplayName("docs/events.md의 메시지면 타입에 맞는 payload로 읽는다")
  void parsesMessagePerType() throws Exception {
    assertThat(
            parser.parse(
                """
                {
                  "eventId": "0b8f6d2e-3c1a-4f7e-9a51-2e0b7d3f9c10",
                  "eventType": "ReservationCancelled",
                  "slotId": 508,
                  "occurredAt": "2026-12-05T18:16:30.120+09:00",
                  "payload": { "reservationId": 9001 }
                }
                """))
        .isEqualTo(new ReceivedEvent(EVENT_ID, 508L, new ReservationCancelledPayload(9001L)));
    assertThat(
            parser.parse(
                """
                {
                  "eventId": "0b8f6d2e-3c1a-4f7e-9a51-2e0b7d3f9c10",
                  "eventType": "OfferExpired",
                  "slotId": 508,
                  "occurredAt": "2026-12-05T18:16:30.120+09:00",
                  "payload": { "reservationId": 9002, "waitlistId": 78 }
                }
                """))
        .isEqualTo(new ReceivedEvent(EVENT_ID, 508L, new OfferExpiredPayload(9002L, 78L)));
  }

  @Test
  @DisplayName("발행 형식으로 쓴 occurredAt을 다시 읽으면 같은 시각이다")
  void readsOccurredAt() throws Exception {
    EventMessage message =
        new EventMessage(
            EVENT_ID,
            EventType.ReservationCancelled,
            508L,
            OffsetDateTime.parse("2026-12-05T18:16:30.120+09:00"),
            objectMapper.readTree("{\"reservationId\": 9001}"));
    String json = objectMapper.writeValueAsString(message);

    assertThat(json).contains("\"occurredAt\":\"2026-12-05T18:16:30.120+09:00\"");
    assertThat(objectMapper.readValue(json, EventMessage.class)).isEqualTo(message);
  }

  @ParameterizedTest
  @NullSource
  @ValueSource(
      strings = {
        "",
        "null",
        "[]",
        "{ \"eventId\": ",
        "{\"eventType\":\"ReservationCancelled\",\"slotId\":508,\"payload\":{\"reservationId\":9001}}",
        "{\"eventId\":\"\",\"eventType\":\"ReservationCancelled\",\"slotId\":508,\"payload\":{\"reservationId\":9001}}",
        "{\"eventId\":\"0b8f6d2e-3c1a-4f7e-9a51-2e0b7d3f9c10\",\"slotId\":508,\"payload\":{\"reservationId\":9001}}",
        "{\"eventId\":\"0b8f6d2e-3c1a-4f7e-9a51-2e0b7d3f9c10\",\"eventType\":\"WaitlistExhausted\",\"slotId\":508,\"payload\":{\"reservationId\":9001}}",
        "{\"eventId\":\"0b8f6d2e-3c1a-4f7e-9a51-2e0b7d3f9c10\",\"eventType\":\"ReservationCancelled\",\"payload\":{\"reservationId\":9001}}",
        "{\"eventId\":\"0b8f6d2e-3c1a-4f7e-9a51-2e0b7d3f9c10\",\"eventType\":\"ReservationCancelled\",\"slotId\":508}",
        "{\"eventId\":\"0b8f6d2e-3c1a-4f7e-9a51-2e0b7d3f9c10\",\"eventType\":\"ReservationCancelled\",\"slotId\":508,\"payload\":null}",
        "{\"eventId\":\"0b8f6d2e-3c1a-4f7e-9a51-2e0b7d3f9c10\",\"eventType\":\"ReservationCancelled\",\"slotId\":508,\"payload\":{}}",
        "{\"eventId\":\"0b8f6d2e-3c1a-4f7e-9a51-2e0b7d3f9c10\",\"eventType\":\"OfferExpired\",\"slotId\":508,\"payload\":{\"reservationId\":9002}}"
      })
  @DisplayName("깨진 JSON이거나 필요한 값이 없거나 모르는 타입이면 UnreadableEventException을 던진다")
  void rejectsUnreadableMessage(String value) {
    assertThatThrownBy(() -> parser.parse(value)).isInstanceOf(UnreadableEventException.class);
  }
}
