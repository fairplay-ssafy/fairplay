package com.fairplay.reservation.dto;

import java.time.OffsetDateTime;

/** 예약 응답의 slot. */
public record ReservationSlotResponse(
    Long slotId,
    Long facilityId,
    String facilityName,
    String spaceName,
    OffsetDateTime startAt,
    OffsetDateTime endAt,
    int price) {}
