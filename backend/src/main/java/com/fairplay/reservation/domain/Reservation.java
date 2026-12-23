package com.fairplay.reservation.domain;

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
 * 예약. 조회용으로만 쓴다.
 *
 * <p>expires_at·confirmed_at을 DB NOW(6)으로 계산해야 해서 생성은 {@code HeldReservationInserter}의 INSERT로 한다. 상태 전이는 {@code
 * ReservationRepository}의 조건부 UPDATE로 한다.
 */
@Getter
@Entity
@Table(name = "reservation")
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class Reservation extends BaseEntity {

  @Column(name = "reservation_no", nullable = false, length = 20)
  private String reservationNo;

  @Column(name = "user_id", nullable = false)
  private Long userId;

  @Column(name = "slot_id", nullable = false)
  private Long slotId;

  @Enumerated(EnumType.STRING)
  @Column(name = "type", nullable = false, length = 20)
  private ReservationType type;

  /** SUCCESSION일 때만 있다. */
  @Column(name = "waitlist_id")
  private Long waitlistId;

  /** HELD의 결제·승계 수락 기한. 무료 일반 예약은 바로 CONFIRMED라 null이다. */
  // DATETIME(6)의 서울 현지 시각을 시간대 변환 없이 읽는다.
  @JdbcTypeCode(SqlTypes.LOCAL_DATE_TIME)
  @Column(name = "expires_at")
  private LocalDateTime expiresAt;

  @JdbcTypeCode(SqlTypes.LOCAL_DATE_TIME)
  @Column(name = "confirmed_at")
  private LocalDateTime confirmedAt;

  @JdbcTypeCode(SqlTypes.LOCAL_DATE_TIME)
  @Column(name = "closed_at")
  private LocalDateTime closedAt;

  @Enumerated(EnumType.STRING)
  @Column(name = "close_reason", length = 20)
  private CloseReason closeReason;

  @Enumerated(EnumType.STRING)
  @Column(name = "status", nullable = false, length = 20)
  private ReservationStatus status;
}
