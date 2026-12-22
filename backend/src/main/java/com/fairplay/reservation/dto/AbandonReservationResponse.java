package com.fairplay.reservation.dto;

import com.fairplay.reservation.domain.CloseReason;
import com.fairplay.reservation.domain.ReservationStatus;

/** POST /api/reservations/{reservationId}/abandon 응답 (docs/api-spec.md 5번). 항상 EXPIRED·ABANDONED다. */
public record AbandonReservationResponse(
    Long reservationId, ReservationStatus status, CloseReason closeReason) {}
