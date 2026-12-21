package com.fairplay.reservation.dto;

import com.fairplay.payment.domain.PaymentStatus;
import com.fairplay.reservation.domain.ReservationType;
import java.time.OffsetDateTime;

/**
 * 홈 결제 필요 카드.
 *
 * @param amount 결제할 금액. 슬롯 가격이다
 * @param latestPaymentStatus 가장 최근 결제의 상태. 결제가 없으면 null
 */
public record ActiveReservationResponse(
    Long reservationId,
    ReservationType type,
    OffsetDateTime expiresAt,
    ReservationSlotResponse slot,
    int amount,
    PaymentStatus latestPaymentStatus) {

  public static ActiveReservationResponse from(MyReservationResponse reservation) {
    return new ActiveReservationResponse(
        reservation.reservationId(),
        reservation.type(),
        reservation.expiresAt(),
        reservation.slot(),
        reservation.slot().price(),
        reservation.latestPaymentStatus());
  }
}
