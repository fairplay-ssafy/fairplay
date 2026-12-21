package com.fairplay.event;

import com.fairplay.event.domain.EventType;
import com.fairplay.event.payload.ReservationCancelledPayload;
import java.util.UUID;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

/** 로그만 남기는 임시 처리기. #70에서 대기 1순위에게 배정하는 처리기로 바꾸고 이 클래스는 지운다. */
@Slf4j
@Component
class ReservationCancelledLoggingHandler
    implements ReservationEventHandler<ReservationCancelledPayload> {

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
    log.info(
        "reservation cancelled event received eventId={} slotId={} reservationId={}",
        eventId,
        slotId,
        payload.reservationId());
  }
}
