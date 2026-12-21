package com.fairplay.event.domain;

/** outbox.status. docs/schema.sql ck_outbox_status 값과 글자까지 같다. */
public enum OutboxStatus {
  PENDING,
  PUBLISHED
}
