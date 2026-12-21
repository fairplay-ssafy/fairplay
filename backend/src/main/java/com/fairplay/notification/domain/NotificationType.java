package com.fairplay.notification.domain;

/** notification.type. docs/schema.sql ck_notification_type 값과 같다. */
public enum NotificationType {
  OFFERED,
  OFFER_EXPIRED,
  HANDED_OVER,
  REFUNDED
}
