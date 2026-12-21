package com.fairplay.reservation.dto;

import com.fairplay.payment.domain.PaymentStatus;
import com.fairplay.reservation.domain.CloseReason;
import com.fairplay.reservation.domain.ReservationStatus;
import com.fairplay.reservation.domain.ReservationType;
import java.time.OffsetDateTime;

/**
 * 내 예약 목록의 항목. 두 탭이 같은 모양이다.
 *
 * @param latestPaymentStatus 가장 최근 결제의 상태. 결제가 없으면 null
 * @param refundAmount 환불한 금액. 환불이 없으면 null (0원 환불과 구분)
 */
public record MyReservationResponse(
    Long reservationId,
    String reservationNo,
    ReservationType type,
    ReservationStatus status,
    OffsetDateTime expiresAt,
    ReservationSlotResponse slot,
    PaymentStatus latestPaymentStatus,
    CloseReason closeReason,
    boolean refunded,
    Integer refundAmount) {}
