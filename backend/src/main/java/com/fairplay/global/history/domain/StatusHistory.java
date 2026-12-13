package com.fairplay.global.history.domain;

import com.fairplay.global.common.BaseEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Table;
import lombok.AccessLevel;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

/**
 * 상태 전이 이력 1행. 대상 테이블이 여러 개라 FK 없이 (targetType, targetId)로 연결한다.
 *
 * <p>직접 만들지 말고 {@link com.fairplay.global.history.StatusHistoryRecorder}로 남긴다.
 */
@Getter
@Entity
@Table(name = "status_history")
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class StatusHistory extends BaseEntity {

  @Enumerated(EnumType.STRING)
  @Column(name = "target_type", nullable = false, length = 20)
  private HistoryTargetType targetType;

  @Column(name = "target_id", nullable = false)
  private Long targetId;

  /** 생성 전이면 null. */
  @Column(name = "from_status", length = 20)
  private String fromStatus;

  @Column(name = "to_status", nullable = false, length = 20)
  private String toStatus;

  @Column(name = "reason", length = 30)
  private String reason;

  /** 이벤트 처리 중 일어난 전이면 원인 이벤트 id (UUID 문자열). 컬럼이 CHAR(36)이라 CHAR로 매핑한다. */
  @JdbcTypeCode(SqlTypes.CHAR)
  @Column(name = "event_id", length = 36)
  private String eventId;

  @Enumerated(EnumType.STRING)
  @Column(name = "status", nullable = false, length = 20)
  private StatusHistoryStatus status;

  @Builder
  private StatusHistory(
      HistoryTargetType targetType,
      Long targetId,
      String fromStatus,
      String toStatus,
      String reason,
      String eventId) {
    this.targetType = targetType;
    this.targetId = targetId;
    this.fromStatus = fromStatus;
    this.toStatus = toStatus;
    this.reason = reason;
    this.eventId = eventId;
    this.status = StatusHistoryStatus.RECORDED;
  }
}
