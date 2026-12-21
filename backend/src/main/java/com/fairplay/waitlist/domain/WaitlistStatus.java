package com.fairplay.waitlist.domain;

/** waitlist.status. docs/schema.sql ck_waitlist_status 값과 글자까지 같다. 활성 대기는 WAITING·OFFERED다. */
public enum WaitlistStatus {
  WAITING,
  OFFERED,
  ASSIGNED,
  OFFER_EXPIRED,
  SKIPPED_LIMIT,
  CANCELLED
}
