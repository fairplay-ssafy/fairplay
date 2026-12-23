package com.fairplay.reservation.dto;

import com.fairplay.global.config.ClockConfig;
import com.fairplay.reservation.domain.Reservation;
import com.fairplay.reservation.domain.ReservationStatus;
import com.fairplay.reservation.domain.ReservationType;
import java.time.OffsetDateTime;

public record ReservationResponse(
    Long reservationId,
    String reservationNo,
    ReservationType type,
    ReservationStatus status,
    OffsetDateTime expiresAt,
    int amount) {

  /**
   * amount는 슬롯 가격이다. expiresAt은 DB의 서울 현지 시각에 +09:00 오프셋을 붙이고, 기한이 없는 무료 일반 예약(CONFIRMED)은
   * null이다.
   */
  public static ReservationResponse of(Reservation reservation, int amount) {
    return new ReservationResponse(
        reservation.getId(),
        reservation.getReservationNo(),
        reservation.getType(),
        reservation.getStatus(),
        reservation.getExpiresAt() == null
            ? null
            : reservation.getExpiresAt().atZone(ClockConfig.SEOUL).toOffsetDateTime(),
        amount);
  }
}
