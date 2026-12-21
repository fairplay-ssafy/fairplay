package com.fairplay.slot.domain;

/** slot.status. docs/schema.sql의 ck_slot_status 값과 같다. "마감"은 status가 아니라 remaining = 0이다. */
public enum SlotStatus {
  ACTIVE,
  INACTIVE
}
