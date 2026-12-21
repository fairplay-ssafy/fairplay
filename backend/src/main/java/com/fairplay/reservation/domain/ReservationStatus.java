package com.fairplay.reservation.domain;

/** reservation.status. docs/schema.sql의 ck_reservation_status 값과 같다. 활성 예약은 HELD와 CONFIRMED다. */
public enum ReservationStatus {
  HELD,
  CONFIRMED,
  CANCELLED,
  EXPIRED
}
