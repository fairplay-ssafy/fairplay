package com.fairplay.reservation.dto;

import com.fairplay.payment.domain.PaymentStatus;
import com.fairplay.reservation.domain.CloseReason;
import com.fairplay.reservation.domain.ReservationStatus;
import com.fairplay.reservation.domain.ReservationType;
import com.fairplay.waitlist.domain.WaitlistStatus;
import java.time.OffsetDateTime;

/**
 * 내 예약 상세.
 *
 * @param cancelDeadline 취소 마감. 취소할 수 없는 상태에도 준다
 * @param cancellable CONFIRMED이고 취소 마감 전일 때만 true. 정확히 마감 시각이면 false
 * @param latestPayment 가장 최근 결제. 결제가 없으면 null
 * @param waitlist 승계 예약의 원래 대기. NORMAL이면 null
 */
public record MyReservationDetailResponse(
    Long reservationId,
    String reservationNo,
    ReservationType type,
    ReservationStatus status,
    String holderName,
    ReservationSlotResponse slot,
    OffsetDateTime expiresAt,
    OffsetDateTime confirmedAt,
    OffsetDateTime cancelDeadline,
    boolean cancellable,
    OffsetDateTime closedAt,
    CloseReason closeReason,
    LatestPayment latestPayment,
    WaitlistInfo waitlist) {

  /** amount는 슬롯 가격이 아니라 실제 결제 금액이다. */
  public record LatestPayment(Long paymentId, PaymentStatus status, int amount) {}

  public record WaitlistInfo(Long waitlistId, WaitlistStatus status) {}
}
