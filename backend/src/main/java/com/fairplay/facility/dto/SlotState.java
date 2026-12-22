package com.fairplay.facility.dto;

/**
 * 슬롯 목록의 슬롯 상태 5종 (docs/api-spec.md 4번 GET /api/facilities/{facilityId}/slots). 저장값이 아니라 조회 때
 * 서버가 계산한다.
 */
public enum SlotState {
  AVAILABLE,
  FULL,
  PAST,
  MY_RESERVATION,
  MY_WAITLIST;

  /**
   * 명세의 판정 순서: 지난 슬롯 → 내 예약(HELD·CONFIRMED) → 내 대기(WAITING·OFFERED) → remaining > 0이면 AVAILABLE →
   * 아니면 FULL.
   *
   * @param past start_at <= NOW(6) (adr/33-slot-list-state-and-counts.md)
   * @param myReservation 이 슬롯에 내 HELD·CONFIRMED 예약이 있다
   * @param myWaitlist 이 슬롯에 내 WAITING·OFFERED 대기가 있다
   * @param available remaining > 0
   */
  public static SlotState of(
      boolean past, boolean myReservation, boolean myWaitlist, boolean available) {
    if (past) {
      return PAST;
    }
    if (myReservation) {
      return MY_RESERVATION;
    }
    if (myWaitlist) {
      return MY_WAITLIST;
    }
    return available ? AVAILABLE : FULL;
  }
}
