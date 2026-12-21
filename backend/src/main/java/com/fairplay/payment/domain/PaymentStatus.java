package com.fairplay.payment.domain;

/** payment.status. docs/schema.sql의 ck_payment_status 값과 같다. */
public enum PaymentStatus {
  REQUESTED,
  PENDING,
  APPROVED,
  FAILED,
  REFUNDED
}
