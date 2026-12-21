package com.fairplay.notification;

import com.fairplay.notification.domain.Notification;
import com.fairplay.notification.domain.NotificationType;
import java.util.Objects;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * 알림 4종을 notification에 저장한다. 받는 사람은 항상 그 예약의 사용자다.
 *
 * <p>알림은 원인 처리와 같은 트랜잭션에서 남아야 한다 (원인 처리가 롤백되면 알림도 없어야 한다). 그래서 MANDATORY로 호출 쪽
 * 트랜잭션에 참여만 하고, 트랜잭션 없이 부르면 IllegalTransactionStateException으로 실패한다.
 *
 * <p><b>호출 순서:</b> 저장할 때 FK 검사 때문에 받는 사람의 users 행과 reservation 행에 공유 잠금이 걸린다. 교착을 피하려면 호출 쪽이
 * 잠금 순서를 정할 때 이 잠금도 함께 본다.
 *
 * <p>예약의 상태·타입은 검사하지 않는다. 호출 쪽의 조건부 UPDATE가 보장한다. 알림 수신 동의(notify_opt_in)와 상관없이 저장하고, 같은
 * 알림을 두 번 저장하는 것도 막지 않는다.
 *
 * <p>잘못된 인자는 프로그래밍 오류라서 BusinessException이 아니라 표준 예외(NPE·IllegalArgumentException)로 던진다.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class NotificationRecorder {

  private final NotificationTargetReader notificationTargetReader;
  private final NotificationRepository notificationRepository;

  /** 대기자에게 자리가 배정됐다. reservationId는 새로 만든 승계 예약이다. */
  @Transactional(propagation = Propagation.MANDATORY)
  public void recordOffered(Long reservationId) {
    NotificationTarget target = getTarget(reservationId);
    save(NotificationType.OFFERED, reservationId, target, NotificationMessage.offered(target));
  }

  /** 배정받은 자리의 결제 기한이 지났다. reservationId는 만료된 승계 예약이다. */
  @Transactional(propagation = Propagation.MANDATORY)
  public void recordOfferExpired(Long reservationId) {
    NotificationTarget target = getTarget(reservationId);
    save(
        NotificationType.OFFER_EXPIRED,
        reservationId,
        target,
        NotificationMessage.offerExpired(target));
  }

  /** 취소한 자리가 다음 대기자에게 넘어갔다. reservationId는 새 승계 예약이 아니라 취소된 원래 예약이다. */
  @Transactional(propagation = Propagation.MANDATORY)
  public void recordHandedOver(Long reservationId) {
    NotificationTarget target = getTarget(reservationId);
    save(
        NotificationType.HANDED_OVER,
        reservationId,
        target,
        NotificationMessage.handedOver(target));
  }

  /** 결제 기한이 지난 뒤 승인된 결제를 환불했다. amount는 환불한 금액(원)이다. */
  @Transactional(propagation = Propagation.MANDATORY)
  public void recordRefunded(Long reservationId, int amount) {
    NotificationTarget target = getTarget(reservationId);
    save(
        NotificationType.REFUNDED,
        reservationId,
        target,
        NotificationMessage.refunded(target, amount));
  }

  private NotificationTarget getTarget(Long reservationId) {
    Objects.requireNonNull(reservationId, "reservationId");
    return notificationTargetReader.get(reservationId);
  }

  private void save(
      NotificationType type,
      Long reservationId,
      NotificationTarget target,
      NotificationMessage message) {
    Notification saved =
        notificationRepository.save(
            Notification.builder()
                .userId(target.userId())
                .type(type)
                .reservationId(reservationId)
                .title(message.title())
                .body(message.body())
                .build());
    log.debug(
        "notification recorded notificationId={} type={} userId={} reservationId={}",
        saved.getId(),
        type,
        target.userId(),
        reservationId);
  }
}
