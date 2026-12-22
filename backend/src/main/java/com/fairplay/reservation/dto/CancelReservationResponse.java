package com.fairplay.reservation.dto;

import com.fairplay.reservation.domain.ReservationStatus;

/** POST /api/reservations/{reservationId}/cancel 응답 (docs/api-spec.md 5번). 환불할 승인 결제가 없었으면 0이다. */
public record CancelReservationResponse(
    Long reservationId, ReservationStatus status, HandOver handOver, int refundAmount) {}
