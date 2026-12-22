package com.fairplay.reservation.dto;

/**
 * 확정 예약 취소 응답의 handOver (docs/api-spec.md 5번).
 *
 * <p>취소 시점에 같은 슬롯에 WAITING 대기가 있으면 WAITLIST, 없으면 OPEN이다. 실제 배정은 이벤트를 소비해 비동기로 하므로 예고일
 * 뿐이다.
 */
public enum HandOver {
  WAITLIST,
  OPEN
}
