package com.fairplay.waitlist.domain;

import com.fairplay.global.common.BaseEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Table;
import java.time.LocalDateTime;
import lombok.AccessLevel;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

/**
 * 대기 1건. 순번은 저장하지 않고 (created_at, id) 순서로 조회할 때 계산한다.
 *
 * <p>상태 전이는 {@code WaitlistRepository}의 조건부 UPDATE로 한다. active_flag는 DB 생성 컬럼이라 매핑하지 않는다.
 */
@Getter
@Entity
@Table(name = "waitlist")
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class Waitlist extends BaseEntity {

  @Column(name = "user_id", nullable = false)
  private Long userId;

  @Column(name = "slot_id", nullable = false)
  private Long slotId;

  // DATETIME(6)의 서울 현지 시각을 시간대 변환 없이 읽는다.
  @JdbcTypeCode(SqlTypes.LOCAL_DATE_TIME)
  @Column(name = "offered_at")
  private LocalDateTime offeredAt;

  @JdbcTypeCode(SqlTypes.LOCAL_DATE_TIME)
  @Column(name = "closed_at")
  private LocalDateTime closedAt;

  @Enumerated(EnumType.STRING)
  @Column(name = "status", nullable = false, length = 20)
  private WaitlistStatus status;

  @Builder
  private Waitlist(Long userId, Long slotId) {
    this.userId = userId;
    this.slotId = slotId;
    this.status = WaitlistStatus.WAITING;
  }
}
