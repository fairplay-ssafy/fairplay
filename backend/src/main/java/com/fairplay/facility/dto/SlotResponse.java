package com.fairplay.facility.dto;

import java.time.OffsetDateTime;

/**
 * 슬롯 목록의 슬롯 하나 (docs/api-spec.md 4번). remaining·pending_assignment는 내리지 않는다.
 *
 * <p>my* 필드는 state가 그 상태일 때만 값이 있고, 아니면 키를 두고 null이다. myRank·myAhead는 MY_WAITLIST이고 대기가
 * WAITING일 때만 값이 있다.
 *
 * @param waitingCount 이 슬롯의 WAITING 대기 수 (adr/33-slot-list-state-and-counts.md)
 * @param myRank 같은 슬롯 WAITING 중 내 앞 사람 수 + 1
 * @param myAhead 같은 슬롯 WAITING 중 내 앞 사람 수
 */
public record SlotResponse(
    Long slotId,
    OffsetDateTime startAt,
    OffsetDateTime endAt,
    int price,
    SlotState state,
    int waitingCount,
    Long myReservationId,
    Long myWaitlistId,
    Integer myRank,
    Integer myAhead) {}
