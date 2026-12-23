package com.fairplay.payment;

import com.fairplay.global.config.ClockConfig;
import com.fairplay.global.error.*;
import com.fairplay.global.history.StatusHistoryRecorder;
import com.fairplay.global.history.domain.HistoryTargetType;
import com.fairplay.payment.domain.PaymentStatus;
import com.fairplay.payment.dto.*;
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

/** 결제·예약·대기·이력을 원자적으로 반영하기 위해 이 Service에서 각 Repository를 함께 사용한다. */
@Service
@RequiredArgsConstructor
@lombok.extern.slf4j.Slf4j
public class PaymentService {
  private final UserRepository users;
  private final SlotRepository slots;
  private final ReservationRepository reservations;
  private final WaitlistRepository waitlists;
  private final PaymentRepository payments;
  private final PaymentStore store;
  private final StatusHistoryRecorder history;

  @org.springframework.beans.factory.annotation.Value("${fairplay.payment.delay-seconds:30}")
  private int delaySeconds;

  public record InProgressData(Long paymentId) {}

  public record ExpiredData(ReservationType type) {}

  /** docs/api-spec.md 10번 표: 승계 예약의 PAYMENT_EXPIRED는 자리가 다음 대기자에게 넘어갔다고 알린다 */
  private static final String SUCCESSION_EXPIRED_MESSAGE = "결제 기한이 지났어요. 자리는 다음 대기자에게 넘어갔어요";

  private static BusinessException expired(Reservation reservation) {
    ExpiredData data = new ExpiredData(reservation.getType());
    if (reservation.getType() == ReservationType.SUCCESSION)
      return new BusinessException(ErrorCode.PAYMENT_EXPIRED, SUCCESSION_EXPIRED_MESSAGE, data);
    return new BusinessException(ErrorCode.PAYMENT_EXPIRED, data);
  }

  @Transactional
  public PaymentResponse pay(Long userId, Long reservationId, CreatePaymentRequest request) {
    if (!List.of("APPROVE", "FAIL", "DELAY").contains(request.scenario())) {
      throw new BusinessException(
          ErrorCode.INVALID_INPUT,
          new InvalidInputData(
              List.of(new InvalidInputData.FieldMessage("scenario", "지원하지 않는 결제 시나리오예요"))));
    }
    users
        .findByIdForUpdate(userId)
        .orElseThrow(() -> new BusinessException(ErrorCode.UNAUTHORIZED));
    PaymentStore.Identity identity = store.identity(reservationId);
    if (identity == null) throw new BusinessException(ErrorCode.NOT_FOUND);
    if (!identity.userId().equals(userId)) throw new BusinessException(ErrorCode.FORBIDDEN);
    // ADR 63·64: users → slot → reservation/waitlist. identity 조회의 값은 불변 식별자만 사용한다.
    var slot =
        slots
            .findByIdForUpdate(identity.slotId())
            .orElseThrow(() -> new BusinessException(ErrorCode.NOT_FOUND));
    Reservation reservation = reservations.findByIdForUpdate(reservationId).orElseThrow();
    if (slot.getPrice() == 0) throw new BusinessException(ErrorCode.INVALID_STATE);

    // 먼저 UNIQUE INSERT로 키를 확보한다. 없는 키를 FOR UPDATE로 읽어 gap lock을 만들지 않는다.
    boolean created =
        store.insert(reservationId, request.idempotencyKey(), request.scenario(), slot.getPrice());
    PaymentStore.Attempt attempt = store.find(request.idempotencyKey());
    if (!attempt.reservationId().equals(reservationId))
      throw new BusinessException(
          ErrorCode.INVALID_INPUT,
          new InvalidInputData(
              List.of(
                  new InvalidInputData.FieldMessage("idempotencyKey", "다른 예약에 사용된 결제 요청 키예요"))));
    if (!created)
      return response(
          attempt.id(),
          attempt.scenario().equals("DELAY")
              ? PaymentStatus.PENDING
              : PaymentStatus.valueOf(attempt.status()),
          reservation);
    var pending = payments.findPendingIds(reservationId);
    if (!pending.isEmpty())
      throw new BusinessException(
          ErrorCode.PAYMENT_IN_PROGRESS, new InProgressData(pending.getFirst()));

    if (reservation.getStatus() != ReservationStatus.HELD) {
      if (reservation.getStatus() == ReservationStatus.EXPIRED
          && reservation.getCloseReason() == CloseReason.TIMEOUT) throw expired(reservation);
      throw new BusinessException(ErrorCode.INVALID_STATE);
    }
    if (reservations.countBeforeExpiry(reservationId) == 0) throw expired(reservation);

    if (request.scenario().equals("DELAY")) {
      if (payments.pendIfRequested(attempt.id(), delaySeconds) == 0) throw expired(reservation);
      history.record(HistoryTargetType.PAYMENT, attempt.id(), null, PaymentStatus.REQUESTED, null);
      history.record(
          HistoryTargetType.PAYMENT,
          attempt.id(),
          PaymentStatus.REQUESTED,
          PaymentStatus.PENDING,
          null);
      return response(attempt.id(), PaymentStatus.PENDING, reservation);
    }
    PaymentStatus result = PaymentStatus.FAILED;
    if (request.scenario().equals("APPROVE")) {
      if (reservations.confirmIfHeld(reservationId) == 0) throw expired(reservation);
      history.record(
          HistoryTargetType.RESERVATION,
          reservationId,
          ReservationStatus.HELD,
          ReservationStatus.CONFIRMED,
          null);
      if (reservation.getType() == ReservationType.SUCCESSION) {
        if (waitlists.assignIfOffered(reservation.getWaitlistId(), userId) == 0)
          throw new BusinessException(ErrorCode.INVALID_STATE);
        history.record(
            HistoryTargetType.WAITLIST,
            reservation.getWaitlistId(),
            WaitlistStatus.OFFERED,
            WaitlistStatus.ASSIGNED,
            null);
      }
      result = PaymentStatus.APPROVED;
    }
    if (payments.completeIfRequested(attempt.id(), result.name()) == 0) throw expired(reservation);
    history.record(HistoryTargetType.PAYMENT, attempt.id(), null, PaymentStatus.REQUESTED, null);
    history.record(HistoryTargetType.PAYMENT, attempt.id(), PaymentStatus.REQUESTED, result, null);
    log.info(
        "payment completed reservationId={} paymentId={} status={}",
        reservationId,
        attempt.id(),
        result);
    return response(attempt.id(), result, reservation);
  }

  private PaymentResponse response(Long id, PaymentStatus result, Reservation reservation) {
    boolean approved = result == PaymentStatus.APPROVED || result == PaymentStatus.REFUNDED;
    return new PaymentResponse(
        id,
        approved ? PaymentStatus.APPROVED : result,
        approved ? ReservationStatus.CONFIRMED : ReservationStatus.HELD,
        approved ? null : reservation.getExpiresAt().atZone(ClockConfig.SEOUL).toOffsetDateTime());
  }
}
