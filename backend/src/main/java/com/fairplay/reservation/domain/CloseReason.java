package com.fairplay.reservation.domain;

/** reservation.close_reason. docs/schema.sql의 ck_reservation_reason 값과 같다. */
public enum CloseReason {
  USER_CANCEL,
  TIMEOUT,
  ABANDONED
}
