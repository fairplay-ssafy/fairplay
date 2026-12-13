package com.fairplay.global.history.domain;

/** status_history.target_type. docs/schema.sql ck_history_target 값과 글자까지 같다. */
public enum HistoryTargetType {
  RESERVATION,
  WAITLIST,
  PAYMENT,
  SLOT
}
