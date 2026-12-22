package com.fairplay.notification.dto;

import com.fairplay.global.config.ClockConfig;
import com.fairplay.notification.domain.Notification;
import com.fairplay.notification.domain.NotificationStatus;
import com.fairplay.notification.domain.NotificationType;
import java.time.OffsetDateTime;

/** 알림 1건 (docs/api-spec.md 8번). 제목·본문은 만든 시점에 저장한 문구 그대로다. */
public record NotificationResponse(
    Long notificationId,
    NotificationType type,
    String title,
    String body,
    Long reservationId,
    boolean read,
    OffsetDateTime createdAt) {

  /** createdAt은 DB의 서울 현지 시각에 +09:00 오프셋을 붙인다. */
  public static NotificationResponse from(Notification notification) {
    return new NotificationResponse(
        notification.getId(),
        notification.getType(),
        notification.getTitle(),
        notification.getBody(),
        notification.getReservationId(),
        notification.getStatus() == NotificationStatus.READ,
        notification.getCreatedAt().atZone(ClockConfig.SEOUL).toOffsetDateTime());
  }
}
