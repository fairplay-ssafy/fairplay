package com.fairplay.event;

import com.fairplay.event.domain.EventType;
import com.fairplay.event.payload.OfferExpiredPayload;
import java.util.UUID;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

/** 로그만 남기는 임시 처리기. #71에서 다음 순번에게 배정하는 처리기로 바꾸고 이 클래스는 지운다. */
@Slf4j
@Component
class OfferExpiredLoggingHandler implements ReservationEventHandler<OfferExpiredPayload> {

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
    log.info(
        "offer expired event received eventId={} slotId={} reservationId={} waitlistId={}",
        eventId,
        slotId,
        payload.reservationId(),
        payload.waitlistId());
  }
}
