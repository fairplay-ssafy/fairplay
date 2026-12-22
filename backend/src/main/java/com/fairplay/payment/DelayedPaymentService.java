package com.fairplay.payment;

import com.fairplay.global.error.*;
import com.fairplay.global.history.StatusHistoryRecorder;
import com.fairplay.global.history.domain.HistoryTargetType;
import com.fairplay.notification.NotificationRecorder;
import com.fairplay.payment.domain.PaymentStatus;
import com.fairplay.reservation.ReservationRepository;
import com.fairplay.reservation.domain.*;
import com.fairplay.slot.SlotRepository;
import com.fairplay.user.UserRepository;
import com.fairplay.waitlist.WaitlistRepository;
import com.fairplay.waitlist.domain.WaitlistStatus;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** 결제·예약·대기·환불 알림의 원자 처리를 위해 Repository를 함께 사용한다. */
@Service
@RequiredArgsConstructor
public class DelayedPaymentService {
  private final PaymentRepository payments;
  private final PaymentStore store;
  private final UserRepository users;
  private final SlotRepository slots;
  private final ReservationRepository reservations;
  private final WaitlistRepository waitlists;
  private final StatusHistoryRecorder history;
  private final NotificationRecorder notifications;

  @Transactional(readOnly = true)
  public List<Long> findDueIds() {
    return payments.findDueIds();
  }

  @Transactional
  public void process(Long id) {
    var payment =
        payments.findById(id).orElseThrow(() -> new BusinessException(ErrorCode.NOT_FOUND));
    var identity = store.identity(payment.getReservationId());
    users
        .findByIdForUpdate(identity.userId())
        .orElseThrow(() -> new BusinessException(ErrorCode.NOT_FOUND));
    slots
        .findByIdForUpdate(identity.slotId())
        .orElseThrow(() -> new BusinessException(ErrorCode.NOT_FOUND));
    var reservation =
        reservations
            .findByIdForUpdate(payment.getReservationId())
            .orElseThrow(() -> new BusinessException(ErrorCode.NOT_FOUND));
    // 후보 조회 뒤 다른 처리기가 완료할 수 있으므로 잠금 조회로 최신 상태를 확인한다.
    if (payments.countDue(id) == 0) return;
    boolean approved = reservations.confirmIfHeld(reservation.getId()) == 1;
    if (approved) {
      history.record(
          HistoryTargetType.RESERVATION,
          reservation.getId(),
          ReservationStatus.HELD,
          ReservationStatus.CONFIRMED,
          null);
      if (reservation.getType() == ReservationType.SUCCESSION) {
        if (waitlists.assignIfOffered(reservation.getWaitlistId(), identity.userId()) == 0)
          throw new BusinessException(ErrorCode.INVALID_STATE);
        history.record(
            HistoryTargetType.WAITLIST,
            reservation.getWaitlistId(),
            WaitlistStatus.OFFERED,
            WaitlistStatus.ASSIGNED,
            null);
      }
    }
    var result = approved ? PaymentStatus.APPROVED : PaymentStatus.REFUNDED;
    if (payments.completeIfPending(id, result.name()) == 0)
      throw new BusinessException(ErrorCode.INVALID_STATE);
    history.record(
        HistoryTargetType.PAYMENT,
        id,
        PaymentStatus.PENDING,
        result,
        approved ? null : "LATE_APPROVAL");
    if (!approved) notifications.recordRefunded(reservation.getId(), payment.getAmount());
  }
}
