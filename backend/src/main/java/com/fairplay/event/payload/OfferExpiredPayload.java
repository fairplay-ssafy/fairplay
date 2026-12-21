package com.fairplay.event.payload;

import com.fairplay.event.domain.EventType;
import java.util.Objects;

/** 승계 예약이 만료됐거나 배정을 포기했다. reservationId는 끝난 승계 예약, waitlistId는 그 예약의 대기다. */
public record OfferExpiredPayload(Long reservationId, Long waitlistId) implements EventPayload {

  public OfferExpiredPayload {
    Objects.requireNonNull(reservationId, "reservationId");
    Objects.requireNonNull(waitlistId, "waitlistId");
  }

  @Override
  public EventType eventType() {
    return EventType.OfferExpired;
  }
}
