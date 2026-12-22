package com.fairplay.payment.dto;

import com.fairplay.payment.domain.PaymentStatus;
import com.fairplay.reservation.domain.ReservationStatus;
import com.fasterxml.jackson.annotation.JsonInclude;
import java.time.OffsetDateTime;

@JsonInclude(JsonInclude.Include.NON_NULL)
public record PaymentResponse(
    Long paymentId,
    PaymentStatus status,
    ReservationStatus reservationStatus,
    OffsetDateTime expiresAt) {}
