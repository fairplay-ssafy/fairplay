package com.fairplay.notification.domain;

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
 * 알림함의 알림 1건. 제목·본문은 만든 시점 문구라 이후 시설·예약 정보가 바뀌어도 그대로 둔다.
 *
 * <p>직접 만들지 말고 {@link com.fairplay.notification.NotificationRecorder}로 남긴다.
 */
@Getter
@Entity
@Table(name = "notification")
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class Notification extends BaseEntity {

  @Column(name = "user_id", nullable = false)
  private Long userId;

  @Enumerated(EnumType.STRING)
  @Column(name = "type", nullable = false, length = 20)
  private NotificationType type;

  /** 결제 화면 딥링크에 쓴다. */
  @Column(name = "reservation_id")
  private Long reservationId;

  @Column(name = "title", nullable = false, length = 100)
  private String title;

  @Column(name = "body", nullable = false, length = 500)
  private String body;

  // DATETIME(6)의 서울 현지 시각을 시간대 변환 없이 읽는다.
  @JdbcTypeCode(SqlTypes.LOCAL_DATE_TIME)
  @Column(name = "read_at")
  private LocalDateTime readAt;

  @Enumerated(EnumType.STRING)
  @Column(name = "status", nullable = false, length = 20)
  private NotificationStatus status;

  @Builder
  private Notification(
      Long userId, NotificationType type, Long reservationId, String title, String body) {
    this.userId = userId;
    this.type = type;
    this.reservationId = reservationId;
    this.title = title;
    this.body = body;
    this.status = NotificationStatus.UNREAD;
  }
}
