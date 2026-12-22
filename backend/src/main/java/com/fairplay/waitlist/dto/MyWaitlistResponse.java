package com.fairplay.waitlist.dto;

import com.fairplay.reservation.dto.ReservationSlotResponse;
import com.fairplay.waitlist.domain.WaitlistStatus;
import java.time.OffsetDateTime;

/**
 * 내 대기 1건 (docs/api-spec.md 7번).
 *
 * <p>OFFERED는 reservationId·expiresAt을, WAITING은 rank·ahead를 채운다. 해당하지 않는 필드는 생략하지 않고 null로 준다.
 */
public record MyWaitlistResponse(
    Long waitlistId,
    WaitlistStatus status,
    Long reservationId,
    OffsetDateTime expiresAt,
    Integer rank,
    Integer ahead,
    ReservationSlotResponse slot) {}
