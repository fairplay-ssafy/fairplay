package com.fairplay.payment.domain;

import com.fairplay.global.common.BaseEntity;
import jakarta.persistence.*;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

/** 결제 조회용 엔티티. INSERT는 중복 키 충돌 후에도 트랜잭션을 유지하도록 JDBC로 수행한다. */
@Getter
@Entity
@Table(name = "payment")
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class Payment extends BaseEntity {
  @Column(name = "reservation_id", nullable = false)
  private Long reservationId;

  @Column(name = "idempotency_key", nullable = false, length = 64)
  private String idempotencyKey;

  @Column(nullable = false, length = 10)
  private String scenario;

  @Column(nullable = false)
  private int amount;

  @Enumerated(EnumType.STRING)
  @Column(nullable = false, length = 20)
  private PaymentStatus status;
}
