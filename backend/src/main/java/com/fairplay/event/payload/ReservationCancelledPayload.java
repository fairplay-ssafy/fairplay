package com.fairplay.event.payload;

import com.fairplay.event.domain.EventType;
import java.util.Objects;

/** 확정 예약이 취소됐다. reservationId는 취소된 예약이다. */
public record ReservationCancelledPayload(Long reservationId) implements EventPayload {

  public ReservationCancelledPayload {
    Objects.requireNonNull(reservationId, "reservationId");
  }

  @Override
  public EventType eventType() {
    return EventType.ReservationCancelled;
  }
}
