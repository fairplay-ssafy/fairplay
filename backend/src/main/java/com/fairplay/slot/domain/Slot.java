package com.fairplay.slot.domain;

import com.fairplay.global.common.BaseEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Table;
import java.time.LocalDateTime;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

/**
 * 예약 단위 (공간 × 2시간).
 *
 * <p>remaining·pendingAssignment는 읽기만 한다. 값은 {@code SlotRepository}의 조건부 UPDATE로만 바꾼다. slot_date는 DB
 * 생성 컬럼이라 매핑하지 않고 SQL에서만 쓴다.
 */
@Getter
@Entity
@Table(name = "slot")
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class Slot extends BaseEntity {

  @Column(name = "space_id", nullable = false)
  private Long spaceId;

  // DATETIME(6)의 서울 현지 시각을 시간대 변환 없이 읽는다.
  @JdbcTypeCode(SqlTypes.LOCAL_DATE_TIME)
  @Column(name = "start_at", nullable = false)
  private LocalDateTime startAt;

  @JdbcTypeCode(SqlTypes.LOCAL_DATE_TIME)
  @Column(name = "end_at", nullable = false)
  private LocalDateTime endAt;

  @Column(name = "price", nullable = false)
  private int price;

  @Column(name = "capacity", nullable = false)
  private int capacity;

  @Column(name = "remaining", nullable = false)
  private int remaining;

  @Column(name = "pending_assignment", nullable = false)
  private int pendingAssignment;

  @Enumerated(EnumType.STRING)
  @Column(name = "status", nullable = false, length = 20)
  private SlotStatus status;
}
