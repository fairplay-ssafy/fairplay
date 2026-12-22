package com.fairplay.reservation;

import com.fairplay.event.OutboxRecorder;
import com.fairplay.event.payload.OfferExpiredPayload;
import com.fairplay.global.error.BusinessException;
import com.fairplay.global.error.ErrorCode;
import com.fairplay.global.history.StatusHistoryRecorder;
import com.fairplay.global.history.domain.HistoryTargetType;
import com.fairplay.notification.NotificationRecorder;
import com.fairplay.reservation.domain.CloseReason;
import com.fairplay.reservation.domain.Reservation;
import com.fairplay.reservation.domain.ReservationStatus;
import com.fairplay.reservation.domain.ReservationType;
import com.fairplay.slot.SlotRepository;
import com.fairplay.user.UserRepository;
import com.fairplay.waitlist.WaitlistRepository;
import com.fairplay.waitlist.domain.WaitlistStatus;
import java.util.List;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 기한이 지난 HELD 예약을 만료한다 (docs/erd.md 상태 흐름, docs/events.md OfferExpired).
 *
 * <ul>
 *   <li>일반 예약: 예약 EXPIRED(TIMEOUT) + remaining + 1 + 이력 1행.
 *   <li>승계 예약: 예약 EXPIRED(TIMEOUT) + 대기 OFFER_EXPIRED + pending_assignment + 1 + OfferExpired outbox + 이력 2행
 *       (event_id = OfferExpired eventId) + OFFER_EXPIRED 알림. 다음 순번 배정은 이벤트를 소비하는 쪽(SuccessionService)이 한다.
 * </ul>
 *
 * <p>예약 상태·대기 상태·자리 수·이벤트·이력·알림이 한 트랜잭션에서 함께 바뀌어야 해서, 순서를 한곳에서 볼 수 있게 각 도메인의 Repository와
 * 기록기를 이 Service에서 직접 부른다.
 *
 * <p><b>잠금 순서</b>는 임시 예약·대기 등록·대기 취소·확정 취소·승계 배정과 같은 users → slot → 예약·대기 행이다 (adr/63, adr/64,
 * adr/70). 예약·대기 status UPDATE와 알림 INSERT는 FK 검사로 예약자의 users 행과 slot 행에 공유 잠금을 걸 수 있으므로, 둘 다 먼저
 * FOR UPDATE로 잡은 뒤에 바꾼다. 만료된 승계 예약의 예약자와 그 대기의 사용자는 같은 사람이라 잠글 users 행은 1개다.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class ReservationExpiryService {
  private static final String REASON_TIMEOUT = CloseReason.TIMEOUT.name();

  private final ReservationRepository reservations;
  private final UserRepository users;
  private final SlotRepository slots;
  private final WaitlistRepository waitlists;
  private final OutboxRecorder outbox;
  private final StatusHistoryRecorder history;
  private final NotificationRecorder notifications;

  @Transactional(readOnly = true)
  public List<Long> findDueIds() {
    return reservations.findExpiredHeldIds();
  }

  /** Scheduler가 트랜잭션 밖에서 한 건씩 호출한다. 후보 조회 이후 바뀐 상태는 UPDATE에서 재검증한다. */
  @Transactional
  public void expire(Long reservationId) {
    // ADR 63·64: 첫 조회는 불변 식별자(user_id, slot_id, type, waitlist_id)만 사용하고
    // users → slot → reservation·waitlist 순서로 잠근다.
    Reservation identity =
        reservations
            .findById(reservationId)
            .orElseThrow(() -> new BusinessException(ErrorCode.NOT_FOUND));
    users
        .findByIdForUpdate(identity.getUserId())
        .orElseThrow(() -> new BusinessException(ErrorCode.NOT_FOUND));
    slots
        .findByIdForUpdate(identity.getSlotId())
        .orElseThrow(() -> new BusinessException(ErrorCode.NOT_FOUND));
    if (identity.getType() == ReservationType.SUCCESSION) {
      expireSuccession(identity);
    } else {
      expireNormal(identity);
    }
  }

  private void expireNormal(Reservation identity) {
    Long reservationId = identity.getId();
    if (reservations.expireNormalIfDue(reservationId) == 0)
      throw new BusinessException(ErrorCode.INVALID_STATE);
    if (slots.increaseRemaining(identity.getSlotId()) == 0)
      throw new BusinessException(ErrorCode.INTERNAL_ERROR);
    history.record(
        HistoryTargetType.RESERVATION,
        reservationId,
        ReservationStatus.HELD,
        ReservationStatus.EXPIRED,
        REASON_TIMEOUT);
  }

  /** users·slot 행을 잠근 뒤에 부른다. */
  private void expireSuccession(Reservation identity) {
    Long reservationId = identity.getId();
    Long slotId = identity.getSlotId();
    Long waitlistId = identity.getWaitlistId();
    // 결제 승인·무료 수락·포기가 먼저 끝냈거나 기한 전이면 0행이다. 아무것도 바꾸지 않고 건너뛴다
    if (reservations.expireSuccessionIfDue(reservationId) == 0)
      throw new BusinessException(ErrorCode.INVALID_STATE);
    // 승계 HELD의 대기는 항상 OFFERED다(정합성 쿼리 ③). 0행이면 데이터가 어긋난 것이라 전부 롤백한다
    if (waitlistId == null || waitlists.expireOfferIfOffered(waitlistId) == 0) {
      log.error(
          "succession expiry waitlist not offered reservationId={} waitlistId={}",
          reservationId,
          waitlistId);
      throw new BusinessException(ErrorCode.INTERNAL_ERROR);
    }
    // 자리는 일반 개방하지 않고 승계 대기 자리로 둔다. remaining은 그대로다
    if (slots.increasePendingAssignment(slotId) == 0)
      throw new BusinessException(ErrorCode.INTERNAL_ERROR);

    // 다음 순번 배정을 일으킬 이벤트를 같은 트랜잭션에서 outbox에 저장만 한다
    UUID eventId = outbox.record(slotId, new OfferExpiredPayload(reservationId, waitlistId));
    String eventIdText = eventId.toString();
    history.record(
        HistoryTargetType.RESERVATION,
        reservationId,
        ReservationStatus.HELD,
        ReservationStatus.EXPIRED,
        REASON_TIMEOUT,
        eventIdText);
    history.record(
        HistoryTargetType.WAITLIST,
        waitlistId,
        WaitlistStatus.OFFERED,
        WaitlistStatus.OFFER_EXPIRED,
        REASON_TIMEOUT,
        eventIdText);
    // 받는 사람은 이미 잠근 예약자 본인이다
    notifications.recordOfferExpired(reservationId);

    log.info(
        "succession reservation expired reservationId={} slotId={} waitlistId={} eventId={}",
        reservationId,
        slotId,
        waitlistId,
        eventId);
  }
}
