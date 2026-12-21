package com.fairplay.reservation.dto;

import jakarta.validation.constraints.NotNull;

public record CreateReservationRequest(@NotNull(message = "예약할 시간을 선택해 주세요") Long slotId) {}
