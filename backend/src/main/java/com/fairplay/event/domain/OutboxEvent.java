package com.fairplay.event.domain;

import com.fairplay.global.common.BaseEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Table;
import java.time.LocalDateTime;
import java.util.UUID;
import lombok.AccessLevel;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import org.hibernate.annotations.CreationTimestamp;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.annotations.SourceType;
import org.hibernate.type.SqlTypes;

/**
 * 발행할 이벤트 1건.
 *
 * <p>직접 만들지 말고 {@link com.fairplay.event.OutboxRecorder}로 남긴다. 발행 결과(status, published_at,
 * attempt_count, last_error)는 {@code OutboxRepository}의 조건부 UPDATE로만 바꾼다.
 */
@Getter
@Entity
@Table(name = "outbox")
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class OutboxEvent extends BaseEntity {

  /** Inbox 멱등 키. 컬럼이 CHAR(36)이라 CHAR로 매핑한다. */
  @JdbcTypeCode(SqlTypes.CHAR)
  @Column(name = "event_id", nullable = false, updatable = false, length = 36)
  private UUID eventId;

  @Enumerated(EnumType.STRING)
  @Column(name = "event_type", nullable = false, updatable = false, length = 50)
  private EventType eventType;

  /** Kafka 메시지 키. 같은 슬롯의 이벤트를 같은 파티션에 모은다. */
  @Column(name = "slot_id", nullable = false, updatable = false)
  private Long slotId;

  /** docs/events.md 메시지 형식의 payload 부분만 담은 JSON 문자열. */
  @JdbcTypeCode(SqlTypes.JSON)
  @Column(name = "payload", nullable = false, updatable = false)
  private String payload;

  // 앱 시계가 아니라 INSERT 문 안의 DB 시각으로 채운다. DATETIME(6)의 서울 현지 시각을 시간대 변환 없이 읽는다.
  @CreationTimestamp(source = SourceType.DB)
  @JdbcTypeCode(SqlTypes.LOCAL_DATE_TIME)
  @Column(name = "occurred_at", nullable = false, updatable = false)
  private LocalDateTime occurredAt;

  @JdbcTypeCode(SqlTypes.LOCAL_DATE_TIME)
  @Column(name = "published_at")
  private LocalDateTime publishedAt;

  @Column(name = "attempt_count", nullable = false)
  private int attemptCount;

  /** 마지막 발행 실패 이유. 나중에 발행에 성공해도 지우지 않는다. */
  @Column(name = "last_error", length = 500)
  private String lastError;

  @Enumerated(EnumType.STRING)
  @Column(name = "status", nullable = false, length = 20)
  private OutboxStatus status;

  @Builder
  private OutboxEvent(UUID eventId, EventType eventType, Long slotId, String payload) {
    this.eventId = eventId;
    this.eventType = eventType;
    this.slotId = slotId;
    this.payload = payload;
    this.status = OutboxStatus.PENDING;
  }
}
