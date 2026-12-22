package com.fairplay.notification;

import com.fairplay.global.error.BusinessException;
import com.fairplay.global.error.ErrorCode;
import com.fairplay.notification.domain.Notification;
import com.fairplay.notification.dto.NotificationListResponse;
import com.fairplay.notification.dto.NotificationResponse;
import java.util.List;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 알림함 조회·읽음 (docs/api-spec.md 8번). 알림 생성은 {@link NotificationRecorder}가 맡는다.
 *
 * <p>읽음은 notification 상태값이지만 status_history 대상이 아니라 이력을 남기지 않는다 (docs/schema.sql status_history).
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class NotificationService {

  private final NotificationRepository notificationRepository;

  /**
   * after가 null이면 내 알림 전체, 있으면 그보다 id가 큰 알림만 준다. after 커밋 순서 한계는 {@link
   * NotificationRepository#findAllByUserIdAfter}에 적었다.
   *
   * <p>목록과 안 읽은 수를 한 트랜잭션에서 읽는다. after가 다른 사람의 알림 id여도 비교 기준으로만 쓰므로 검사하지 않는다.
   */
  @Transactional(readOnly = true)
  public NotificationListResponse getMyNotifications(Long userId, Long after) {
    List<Notification> notifications =
        after == null
            ? notificationRepository.findAllByUserId(userId)
            : notificationRepository.findAllByUserIdAfter(userId, after);
    return new NotificationListResponse(
        notificationRepository.countUnread(userId),
        notifications.stream().map(NotificationResponse::from).toList());
  }

  /** 없는 알림이면 404, 남의 알림이면 403이다. 이미 읽은 알림이면 아무것도 바꾸지 않고 정상으로 끝난다 (명세: 둘 다 204). */
  @Transactional
  public void read(Long userId, Long notificationId) {
    Notification notification =
        notificationRepository
            .findById(notificationId)
            .orElseThrow(() -> new BusinessException(ErrorCode.NOT_FOUND));
    if (!notification.getUserId().equals(userId)) {
      throw new BusinessException(ErrorCode.FORBIDDEN);
    }
    int updated = notificationRepository.readIfUnread(notificationId, userId);
    log.debug(
        "notification read notificationId={} userId={} updated={}",
        notificationId,
        userId,
        updated);
  }

  /** 그때 안 읽은 내 알림을 모두 읽음으로 바꾼다. 바꿀 알림이 없어도 정상이다. */
  @Transactional
  public void readAll(Long userId) {
    int updated = notificationRepository.readAllUnread(userId);
    log.debug("notifications read all userId={} updated={}", userId, updated);
  }
}
