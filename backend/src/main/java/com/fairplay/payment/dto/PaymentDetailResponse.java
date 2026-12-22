package com.fairplay.payment.dto;

import com.fairplay.payment.domain.PaymentStatus;
import com.fairplay.reservation.domain.ReservationStatus;
import java.time.OffsetDateTime;

public record PaymentDetailResponse(
    Long paymentId,
    Long reservationId,
    String scenario,
    PaymentStatus status,
    int amount,
    OffsetDateTime requestedAt,
    OffsetDateTime respondedAt,
    OffsetDateTime refundedAt,
    String refundReason,
    ReservationStatus reservationStatus) {}
