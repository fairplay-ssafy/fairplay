package com.fairplay.reservation;

import com.fairplay.event.OutboxRecorder;
import com.fairplay.event.payload.ReservationCancelledPayload;
import com.fairplay.global.error.BusinessException;
import com.fairplay.global.error.ErrorCode;
import com.fairplay.global.history.StatusHistoryRecorder;
import com.fairplay.global.history.domain.HistoryTargetType;
import com.fairplay.payment.PaymentQueryService;
import com.fairplay.payment.PaymentRefunder;
import com.fairplay.payment.PaymentRefunder.ApprovedPayment;
import com.fairplay.payment.domain.PaymentStatus;
import com.fairplay.reservation.domain.CloseReason;
import com.fairplay.reservation.domain.Reservation;
import com.fairplay.reservation.domain.ReservationStatus;
import com.fairplay.reservation.domain.ReservationType;
import com.fairplay.reservation.dto.AbandonReservationResponse;
import com.fairplay.reservation.dto.CancelReservationResponse;
import com.fairplay.reservation.dto.HandOver;
import com.fairplay.reservation.dto.HoldResult;
import com.fairplay.reservation.dto.ReservationResponse;
import com.fairplay.reservation.dto.SlotFullData;
import com.fairplay.slot.SlotRepository;
import com.fairplay.slot.domain.Slot;
import com.fairplay.user.UserRepository;
import com.fairplay.waitlist.WaitlistRepository;
import com.fairplay.waitlist.domain.WaitlistStatus;
import java.util.Optional;
import java.util.UUID;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 임시 예약(HOLD) 생성, 임시 예약·배정 포기, 확정 예약 취소.
 *
 * <p>사용자 행 잠금, 자리 수 변경, 예약·결제 상태 변경, 이벤트·이력 저장이 한 트랜잭션에서 정해진 순서로 일어나야 한다. 순서를 한눈에 볼
 * 수 있게 user·slot 도메인의 Service를 거치지 않고 여기서 Repository를 직접 부른다. 결제 환불만 payment 도메인의 {@link
 * PaymentRefunder}에, 포기 전 결제 대기 확인만 {@link PaymentQueryService}에 맡긴다.
 */
@Slf4j
@Service
public class ReservationService {

  private final UserRepository userRepository;
  private final SlotRepository slotRepository;
  private final ReservationRepository reservationRepository;
  private final HeldReservationInserter heldReservationInserter;
  private final PaymentRefunder paymentRefunder;
  private final PaymentQueryService paymentQueryService;
  private final HeldReservationReleaser heldReservationReleaser;
  private final OutboxRecorder outboxRecorder;
  private final StatusHistoryRecorder statusHistoryRecorder;
  private final WaitlistRepository waitlistRepository;
  private final int cancelDeadlineMinutes;

  ReservationService(
      UserRepository userRepository,
      SlotRepository slotRepository,
      ReservationRepository reservationRepository,
      HeldReservationInserter heldReservationInserter,
      PaymentRefunder paymentRefunder,
      PaymentQueryService paymentQueryService,
      HeldReservationReleaser heldReservationReleaser,
      OutboxRecorder outboxRecorder,
      StatusHistoryRecorder statusHistoryRecorder,
      WaitlistRepository waitlistRepository,
      @Value("${fairplay.cancel.deadline-minutes}") int cancelDeadlineMinutes) {
    this.userRepository = userRepository;
    this.slotRepository = slotRepository;
    this.reservationRepository = reservationRepository;
    this.heldReservationInserter = heldReservationInserter;
    this.paymentRefunder = paymentRefunder;
    this.paymentQueryService = paymentQueryService;
    this.heldReservationReleaser = heldReservationReleaser;
    this.outboxRecorder = outboxRecorder;
    this.statusHistoryRecorder = statusHistoryRecorder;
    this.waitlistRepository = waitlistRepository;
    this.cancelDeadlineMinutes = cancelDeadlineMinutes;
  }

  /**
   * 슬롯의 자리를 임시로 잡는다. 이 슬롯에 이미 내 활성 예약이 있으면 새로 만들지 않고 그 예약을 돌려준다.
   *
   * <p>무료 슬롯(price 0)은 결제 없이 바로 CONFIRMED로 만든다 (docs/api-spec.md 5번). 잠금·한도·정원 검사와 자리 차감은 유료와
   * 같고, 결제 기한(expires_at)이 없으며 payment 행과 이벤트는 만들지 않는다.
   */
  @Transactional
  public HoldResult hold(Long userId, Long slotId) {
    // 1. 같은 사용자의 요청을 한 줄로 세운다. 스냅샷이 잠금 뒤에 만들어지도록 반드시 첫 쿼리로 둔다.
    userRepository
        .findByIdForUpdate(userId)
        .orElseThrow(() -> new BusinessException(ErrorCode.UNAUTHORIZED));

    Slot slot =
        slotRepository
            .findById(slotId)
            .orElseThrow(() -> new BusinessException(ErrorCode.NOT_FOUND));
    int amount = slot.getPrice();

    // 2. 중복 클릭: 이미 잡은 예약을 그대로 돌려준다.
    Optional<Reservation> active = reservationRepository.findActive(userId, slotId);
    if (active.isPresent()) {
      return new HoldResult(false, ReservationResponse.of(active.get(), amount));
    }

    // 3. 지난 슬롯·운영 중이 아닌 슬롯, 1인 한도(같은 날 1건)
    if (slotRepository.countOpen(slotId) == 0) {
      throw new BusinessException(ErrorCode.INVALID_STATE);
    }
    if (reservationRepository.countActiveOnSameDate(userId, slotId) > 0) {
      throw new BusinessException(ErrorCode.DAILY_LIMIT_EXCEEDED);
    }

    // 4. 자리 차감. 예약 INSERT의 FK 검사가 슬롯 행을 공유 잠금하므로, 교착을 피하려면 차감이 먼저다.
    if (slotRepository.decreaseRemaining(slotId) == 0) {
      int waitingCount = reservationRepository.countWaiting(slotId);
      throw new BusinessException(ErrorCode.SLOT_FULL, new SlotFullData(waitingCount));
    }

    // 5. 예약 생성. 유료는 HELD, 무료는 바로 CONFIRMED. 기한·확정 시각은 DB가 계산하므로 저장된 행을 다시 읽는다.
    boolean free = amount == 0;
    Long reservationId =
        free
            ? heldReservationInserter.insertConfirmed(userId, slotId)
            : heldReservationInserter.insert(userId, slotId);
    Reservation reservation = reservationRepository.findById(reservationId).orElseThrow();

    // 6. 상태 이력 (생성이라 from은 null)
    statusHistoryRecorder.record(
        HistoryTargetType.RESERVATION, reservationId, null, reservation.getStatus(), null);

    if (free) {
      log.info("free reservation confirmed reservationId={} slotId={}", reservationId, slotId);
    } else {
      log.info("reservation held reservationId={} slotId={}", reservationId, slotId);
    }
    return new HoldResult(true, ReservationResponse.of(reservation, amount));
  }

  /**
   * 내 HELD 예약(일반 임시 예약·승계 배정)을 포기한다 (docs/api-spec.md 5번 abandon). 기한 만료와 똑같이 처리한다: 일반 예약은 자리를
   * 반환하고, 승계 예약은 대기를 OFFER_EXPIRED로 바꾸고 승계 대기 자리를 1 늘린 뒤 OfferExpired로 다음 순번에게 넘긴다. 이력 reason은
   * ABANDONED이고, 포기한 본인에게는 알림을 남기지 않는다(adr/71-offer-expired-notification.md).
   *
   * <p>없으면 404, 남의 예약이면 상태와 상관없이 403. HELD이고 결과를 기다리는 결제(PENDING)가 있으면 PAYMENT_IN_PROGRESS(data
   * 없음). 그 밖에 HELD가 아니거나(확정·만료·이미 포기) 기한이 지났으면 INVALID_STATE다. 기한이 지난 HELD는 만료 Scheduler가
   * TIMEOUT으로 처리한다.
   *
   * <p><b>잠금 순서</b>는 만료·결제·확정 취소·승계 배정과 같은 users → slot → 예약·대기 행이다 (adr/63, adr/64, adr/70).
   *
   * <ul>
   *   <li>users를 첫 쿼리로 잠근다. 같은 사용자의 포기·결제·임시 예약이 차례로 처리되고, 예약 행의 일반 읽기는 그 뒤에 스냅샷을 만든다.
   *       두 번째 포기는 EXPIRED를 읽어 INVALID_STATE가 된다.
   *   <li>예약 행은 잠그지 않고 읽는다. user_id·slot_id·type·waitlist_id는 바뀌지 않아 그 값으로 404·403을 판정하고 slot을
   *       찾아도 정확하다. 승계 예약의 예약자와 그 대기의 사용자는 같은 사람이라 잠글 users 행은 1개다.
   *   <li>예약·대기 status UPDATE는 FK 검사로 users·slot 행에 공유 잠금을 걸 수 있어, slot을 예약·결제·대기 행보다 먼저 FOR
   *       UPDATE로 잡는다.
   *   <li>상태와 기한은 읽은 값이나 Java 시각이 아니라 조건부 UPDATE 한 문장이 최신 커밋 값과 DB NOW(6)으로 판정한다.
   * </ul>
   */
  @Transactional
  public AbandonReservationResponse abandon(Long userId, Long reservationId) {
    // 1. 같은 사용자의 요청을 한 줄로 세운다. 반드시 첫 쿼리로 둔다.
    userRepository
        .findByIdForUpdate(userId)
        .orElseThrow(() -> new BusinessException(ErrorCode.UNAUTHORIZED));

    // 2. 예약 행은 잠그지 않고 읽는다. 소유자가 아니면 상태와 상관없이 403
    Reservation reservation =
        reservationRepository
            .findById(reservationId)
            .orElseThrow(() -> new BusinessException(ErrorCode.NOT_FOUND));
    if (!reservation.getUserId().equals(userId)) {
      throw new BusinessException(ErrorCode.FORBIDDEN);
    }
    Long slotId = reservation.getSlotId();

    // 3. 만료·결제·배정과 같은 순서로 slot을 예약·결제·대기 행보다 먼저 잠근다. FK라 slot 행은 항상 있다.
    slotRepository
        .findByIdForUpdate(slotId)
        .orElseThrow(() -> new BusinessException(ErrorCode.NOT_FOUND));

    // 4. 결과를 기다리는 결제가 있으면 포기하지 않는다. 포기 직후 승인이 도착해 자동 환불되는 경우를 줄인다.
    // 결제를 바꾸는 쪽도 users 행을 먼저 잠가, 1번 뒤에 읽은 상태와 결제 대기 여부는 최신이다.
    if (reservation.getStatus() == ReservationStatus.HELD
        && paymentQueryService.hasPending(reservationId)) {
      throw new BusinessException(ErrorCode.PAYMENT_IN_PROGRESS);
    }

    // 5. HELD이고 기한 전일 때만 EXPIRED(ABANDONED)로 바꾼다
    if (reservationRepository.abandonIfHeld(reservationId, userId) == 0) {
      throw new BusinessException(ErrorCode.INVALID_STATE);
    }

    // 6. 기한 만료와 같은 자리 반환·대기·이벤트·이력. 알림은 남기지 않는다.
    if (reservation.getType() == ReservationType.SUCCESSION) {
      UUID eventId =
          heldReservationReleaser.releaseSuccession(
              reservationId, slotId, reservation.getWaitlistId(), CloseReason.ABANDONED);
      log.info(
          "succession reservation abandoned reservationId={} slotId={} waitlistId={} eventId={}",
          reservationId,
          slotId,
          reservation.getWaitlistId(),
          eventId);
    } else {
      heldReservationReleaser.releaseNormal(slotId, reservationId, CloseReason.ABANDONED);
      log.info("reservation abandoned reservationId={} slotId={}", reservationId, slotId);
    }
    return new AbandonReservationResponse(
        reservationId, ReservationStatus.EXPIRED, CloseReason.ABANDONED);
  }

  /**
   * 내 CONFIRMED 예약을 취소하고 승인 결제를 모의 환불한다. 없으면 404, 남의 예약이면 상태와 상관없이 403, CONFIRMED가 아니면
   * INVALID_STATE, 이용 시작 cancelDeadlineMinutes분 전부터는 CANCEL_DEADLINE_PASSED다 (docs/api-spec.md 5번).
   *
   * <p>대기 취소와 같은 users → slot 순서로 먼저 잠근 뒤 바꾼다 (adr/63-lock-slot-before-waitlist.md,
   * adr/64-waitlist-cancel-lock-order.md).
   *
   * <ul>
   *   <li>예약 status UPDATE는 active_flag(생성 컬럼)와 그것을 포함한 인덱스를 다시 써 부모 행 users·slot에 잠금을 잡을 수 있다
   *       (ADR 64의 추정). 잠그지 않으면 slot을 먼저 잠그는 배정(#70)과 교착이 날 수 있어, users·slot을 먼저 X 잠금으로 잡는다.
   *   <li>users를 첫 쿼리로 잠그므로 같은 사용자의 취소가 차례로 처리되고, 예약 행의 일반 읽기는 그 뒤에 스냅샷을 만든다. 두 번째
   *       취소는 CANCELLED를 읽어 INVALID_STATE가 된다.
   *   <li>예약 행은 잠그지 않고 읽는다. user_id·slot_id는 바뀌지 않아 그 값으로 404·403을 판정하고 slot을 찾아도 정확하다.
   *   <li>상태와 마감은 읽은 값이나 Java 시각이 아니라 조건부 UPDATE 한 문장이 최신 커밋 값과 DB NOW(6)으로 판정한다. 0행일 때만
   *       읽은 상태로 오류 코드를 고른다.
   *   <li>handOver는 slot을 잠근 뒤 잠금 읽기로 본다. 일반 SELECT는 slot 잠금을 기다리는 동안 커밋된 대기 등록을 놓친다.
   * </ul>
   */
  @Transactional
  public CancelReservationResponse cancel(Long userId, Long reservationId) {
    // 1. 같은 사용자의 요청을 한 줄로 세운다. 반드시 첫 쿼리로 둔다.
    userRepository
        .findByIdForUpdate(userId)
        .orElseThrow(() -> new BusinessException(ErrorCode.UNAUTHORIZED));

    // 2. 예약 행은 잠그지 않고 읽는다. 소유자가 아니면 상태와 상관없이 403
    Reservation reservation =
        reservationRepository
            .findById(reservationId)
            .orElseThrow(() -> new BusinessException(ErrorCode.NOT_FOUND));
    if (!reservation.getUserId().equals(userId)) {
      throw new BusinessException(ErrorCode.FORBIDDEN);
    }
    ReservationStatus readStatus = reservation.getStatus();
    Long slotId = reservation.getSlotId();

    // 3. 배정·대기 등록과 같은 순서로 slot을 예약·결제·대기 행보다 먼저 잠근다. FK라 slot 행은 항상 있다.
    Slot slot =
        slotRepository
            .findByIdForUpdate(slotId)
            .orElseThrow(() -> new BusinessException(ErrorCode.NOT_FOUND));

    // 4. CONFIRMED이고 마감 전일 때만 CANCELLED로 바꾼다
    if (reservationRepository.cancelIfConfirmedBeforeDeadline(
            reservationId, userId, cancelDeadlineMinutes)
        == 0) {
      throw new BusinessException(
          readStatus == ReservationStatus.CONFIRMED
              ? ErrorCode.CANCEL_DEADLINE_PASSED
              : ErrorCode.INVALID_STATE);
    }

    // 5. 승인 결제를 모의 환불한다. CONFIRMED인데 승인 결제가 없으면 취소는 진행하고 환불액 0으로 둔다.
    // 무료 예약은 결제 행이 없는 것이 정상이라 경고하지 않는다. 판정은 잠근 slot의 가격으로 한다.
    Optional<ApprovedPayment> payment = paymentRefunder.findApproved(reservationId);
    if (payment.isPresent()) {
      // 행을 잠근 뒤라 0행이면 프로그래밍 오류다
      if (paymentRefunder.refundIfApproved(payment.get().paymentId()) == 0) {
        throw new IllegalStateException(
            "approved payment not refunded paymentId=" + payment.get().paymentId());
      }
    } else if (slot.getPrice() > 0) {
      log.warn(
          "confirmed reservation has no approved payment reservationId={} userId={}",
          reservationId,
          userId);
    }
    int refundAmount = payment.map(ApprovedPayment::amount).orElse(0);

    // 6. 취소된 자리는 승계 처리 대기로 둔다. 배정이나 개방은 이벤트를 소비하는 쪽(#70)이 한다.
    if (slotRepository.increasePendingAssignment(slotId) == 0) {
      throw new IllegalStateException("slot not updated slotId=" + slotId);
    }

    // 7. 배정을 일으킬 이벤트를 같은 트랜잭션에서 outbox에 저장만 한다
    UUID eventId = outboxRecorder.record(slotId, new ReservationCancelledPayload(reservationId));

    // 8. 상태 이력. 예약 이력의 event_id로 이 취소와 그 뒤 배정을 잇는다.
    statusHistoryRecorder.record(
        HistoryTargetType.RESERVATION,
        reservationId,
        ReservationStatus.CONFIRMED,
        ReservationStatus.CANCELLED,
        null,
        eventId.toString());
    payment.ifPresent(
        approved ->
            statusHistoryRecorder.record(
                HistoryTargetType.PAYMENT,
                approved.paymentId(),
                PaymentStatus.APPROVED,
                PaymentStatus.REFUNDED,
                PaymentRefunder.REASON_RESERVATION_CANCELLED));

    // 9. 취소 시점의 WAITING 대기 유무로 안내 문구만 정한다. 실제 배정은 비동기다.
    HandOver handOver =
        reservationRepository.existsWaitingForShare(slotId) ? HandOver.WAITLIST : HandOver.OPEN;

    log.info(
        "reservation cancelled reservationId={} slotId={} eventId={} refundAmount={} handOver={}",
        reservationId,
        slotId,
        eventId,
        refundAmount,
        handOver);
    return new CancelReservationResponse(
        reservationId, ReservationStatus.CANCELLED, handOver, refundAmount);
  }

  /**
   * 내 무료 승계 HELD 예약을 수락해 확정한다 (docs/api-spec.md 5번 confirm). 예약은 CONFIRMED(confirmed_at NOW(6)), 연결된
   * 대기는 ASSIGNED가 되고 이력 2행(reason 없음)을 남긴다. payment·outbox·알림은 만들지 않고 정원 카운터도 바꾸지 않는다. 배정 때 이미
   * 자리를 잡았기 때문이다.
   *
   * <p>오류 순서: 없으면 404, 남의 예약이면 상태와 상관없이 403, 일반 예약이거나 유료 슬롯이면 INVALID_STATE. 이미 CONFIRMED면 상태·이력을
   * 더하지 않고 200으로 같은 예약을 돌려준다. 그 밖에 HELD가 아니거나 기한이 지났거나 대기가 OFFERED가 아니면 INVALID_STATE다.
   *
   * <p><b>잠금 순서</b>는 포기·만료·결제·승계 배정과 같은 users → slot → 예약·대기 행이다 (adr/63, adr/64, adr/70). users를
   * 첫 쿼리로 잠가 같은 사용자의 수락·포기·결제가 차례로 처리되고, 예약 행의 일반 읽기는 그 뒤에 스냅샷을 만든다. 두 번째 수락은
   * CONFIRMED를 읽어 200이 된다. 상태와 기한은 조건부 UPDATE 한 문장이 최신 커밋 값과 DB NOW(6)으로 판정한다.
   */
  @Transactional
  public ReservationResponse confirmFreeSuccession(Long userId, Long reservationId) {
    // 1. 같은 사용자의 요청을 한 줄로 세운다. 반드시 첫 쿼리로 둔다.
    userRepository
        .findByIdForUpdate(userId)
        .orElseThrow(() -> new BusinessException(ErrorCode.UNAUTHORIZED));

    // 2. 예약 행은 잠그지 않고 읽는다. 소유자가 아니면 상태와 상관없이 403
    Reservation reservation =
        reservationRepository
            .findById(reservationId)
            .orElseThrow(() -> new BusinessException(ErrorCode.NOT_FOUND));
    if (!reservation.getUserId().equals(userId)) {
      throw new BusinessException(ErrorCode.FORBIDDEN);
    }
    Long slotId = reservation.getSlotId();

    // 3. 만료·포기·배정과 같은 순서로 slot을 예약·대기 행보다 먼저 잠근다. FK라 slot 행은 항상 있다.
    Slot slot =
        slotRepository
            .findByIdForUpdate(slotId)
            .orElseThrow(() -> new BusinessException(ErrorCode.NOT_FOUND));

    // 4. 무료 승계 예약만 수락한다. 유료 승계는 결제 API로, 무료 일반 예약은 생성 때 확정된다.
    if (reservation.getType() != ReservationType.SUCCESSION || slot.getPrice() != 0) {
      throw new BusinessException(ErrorCode.INVALID_STATE);
    }

    // 5. 이미 수락했으면 상태·이력을 더하지 않고 같은 예약을 돌려준다
    if (reservation.getStatus() == ReservationStatus.CONFIRMED) {
      return ReservationResponse.of(reservation, slot.getPrice());
    }

    // 6. HELD이고 기한 전일 때만 CONFIRMED로, 대기는 OFFERED일 때만 ASSIGNED로 바꾼다.
    // 대기 쪽이 0행이면 예외로 예약 확정까지 롤백한다.
    if (reservationRepository.confirmIfHeld(reservationId) == 0) {
      throw new BusinessException(ErrorCode.INVALID_STATE);
    }
    Long waitlistId = reservation.getWaitlistId();
    if (waitlistRepository.assignIfOffered(waitlistId, userId) == 0) {
      throw new BusinessException(ErrorCode.INVALID_STATE);
    }

    // 7. 상태 이력 2행
    statusHistoryRecorder.record(
        HistoryTargetType.RESERVATION,
        reservationId,
        ReservationStatus.HELD,
        ReservationStatus.CONFIRMED,
        null);
    statusHistoryRecorder.record(
        HistoryTargetType.WAITLIST,
        waitlistId,
        WaitlistStatus.OFFERED,
        WaitlistStatus.ASSIGNED,
        null);

    // 8. confirmed_at은 DB가 정하므로 저장된 행을 다시 읽는다
    Reservation confirmed = reservationRepository.findById(reservationId).orElseThrow();
    log.info(
        "free succession confirmed reservationId={} slotId={} waitlistId={}",
        reservationId,
        slotId,
        waitlistId);
    return ReservationResponse.of(confirmed, slot.getPrice());
  }
}
