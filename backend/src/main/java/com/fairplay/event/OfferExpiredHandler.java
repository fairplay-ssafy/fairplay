package com.fairplay.event;

import com.fairplay.event.domain.EventType;
import com.fairplay.event.payload.OfferExpiredPayload;
import com.fairplay.waitlist.SuccessionService;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

/** 승계 예약 만료·배정 포기로 생긴 자리를 다음 순번에게 배정한다 (docs/events.md OfferExpired). 처리는 {@link SuccessionService}가 한다. */
@Component
@RequiredArgsConstructor
class OfferExpiredHandler implements ReservationEventHandler<OfferExpiredPayload> {

  private final SuccessionService successionService;

  @Override
  public EventType eventType() {
    return EventType.OfferExpired;
  }

  @Override
  public Class<OfferExpiredPayload> payloadType() {
    return OfferExpiredPayload.class;
  }

  @Override
  public void handle(UUID eventId, Long slotId, OfferExpiredPayload payload) {
    successionService.assignAfterOfferExpired(
        eventId, slotId, payload.reservationId(), payload.waitlistId());
  }
}
