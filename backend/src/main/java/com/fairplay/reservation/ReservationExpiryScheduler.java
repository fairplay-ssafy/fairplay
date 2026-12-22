package com.fairplay.reservation;

import com.fairplay.global.error.BusinessException;
import com.fairplay.global.error.ErrorCode;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Slf4j
@Component
@RequiredArgsConstructor
public class ReservationExpiryScheduler {
  private final ReservationExpiryService expiry;

  @Scheduled(fixedDelayString = "${fairplay.reservation.expiry-interval:5s}")
  public void expireDue() {
    for (Long id : expiry.findDueIds()) {
      try {
        expiry.expire(id);
      } catch (BusinessException e) {
        if (e.getErrorCode() == ErrorCode.INVALID_STATE) {
          log.debug("reservation expiry skipped reservationId={} reason=state_changed", id);
        } else {
          log.error("reservation expiry failed reservationId={}", id, e);
        }
      } catch (RuntimeException e) {
        log.error("reservation expiry failed reservationId={}", id, e);
      }
    }
  }
}
