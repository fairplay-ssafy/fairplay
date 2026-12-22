package com.fairplay.event;

import com.fairplay.event.domain.EventType;
import com.fairplay.event.payload.ReservationCancelledPayload;
import com.fairplay.waitlist.SuccessionService;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

/** 확정 예약 취소로 생긴 자리를 대기 1순위에게 배정한다 (docs/events.md ReservationCancelled). 처리는 {@link SuccessionService}가 한다. */
@Component
@RequiredArgsConstructor
class ReservationCancelledHandler implements ReservationEventHandler<ReservationCancelledPayload> {

  private final SuccessionService successionService;

  @Override
  public EventType eventType() {
    return EventType.ReservationCancelled;
  }

  @Override
  public Class<ReservationCancelledPayload> payloadType() {
    return ReservationCancelledPayload.class;
  }

  @Override
  public void handle(UUID eventId, Long slotId, ReservationCancelledPayload payload) {
    successionService.assignAfterCancel(eventId, slotId, payload.reservationId());
  }
}
