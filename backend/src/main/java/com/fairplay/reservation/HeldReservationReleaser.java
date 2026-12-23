package com.fairplay.reservation;

import com.fairplay.event.OutboxRecorder;
import com.fairplay.event.payload.OfferExpiredPayload;
import com.fairplay.global.error.BusinessException;
import com.fairplay.global.error.ErrorCode;
import com.fairplay.global.history.StatusHistoryRecorder;
import com.fairplay.global.history.domain.HistoryTargetType;
import com.fairplay.reservation.domain.CloseReason;
import com.fairplay.reservation.domain.ReservationStatus;
import com.fairplay.slot.SlotRepository;
import com.fairplay.waitlist.WaitlistRepository;
import com.fairplay.waitlist.domain.WaitlistStatus;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * HELD 예약이 EXPIRED로 바뀐 뒤 그 자리를 되돌린다. 기한 만료(TIMEOUT, {@link ReservationExpiryService})와 포기(ABANDONED,
 * {@link ReservationService#abandon})가 똑같이 처리해야 해서 한곳에 둔다 (docs/api-spec.md 5번 abandon "기한 만료와 똑같이
 * 처리").
 *
 * <ul>
 *   <li>일반 예약: remaining + 1 + 예약 이력 1행.
 *   <li>승계 예약: 대기 OFFER_EXPIRED + pending_assignment + 1 + OfferExpired outbox + 이력 2행(event_id = OfferExpired
 *       eventId). 다음 순번 배정은 이벤트를 소비하는 쪽(SuccessionService)이 한다.
 * </ul>
 *
 * <p>예약 행의 HELD → EXPIRED 조건부 UPDATE는 부르는 쪽이 먼저 한다. 판정 조건(기한 전·후, 소유자)이 서로 달라서다. 알림도 부르는 쪽이
 * 정한다: 만료는 OFFER_EXPIRED 알림을 남기고, 포기는 남기지 않는다(adr/71-offer-expired-notification.md).
 *
 * <p>부르는 쪽이 users → slot 행을 FOR UPDATE로 잡고 예약 행을 바꾼 뒤에 부른다(adr/63, adr/64, adr/70). 여기서 바꾸는 대기
 * status와 이력·outbox INSERT는 새 잠금 순서를 만들지 않는다. 호출 쪽 트랜잭션에만 참여한다.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class HeldReservationReleaser {

  private final SlotRepository slots;
  private final WaitlistRepository waitlists;
  private final OutboxRecorder outbox;
  private final StatusHistoryRecorder history;

  /** 일반 예약의 자리를 반환하고 HELD → EXPIRED 이력을 남긴다. */
  @Transactional(propagation = Propagation.MANDATORY)
  public void releaseNormal(Long slotId, Long reservationId, CloseReason reason) {
    if (slots.increaseRemaining(slotId) == 0) throw new BusinessException(ErrorCode.INTERNAL_ERROR);
    history.record(
        HistoryTargetType.RESERVATION,
        reservationId,
        ReservationStatus.HELD,
        ReservationStatus.EXPIRED,
        reason.name());
  }

  /**
   * 승계 예약의 대기를 OFFER_EXPIRED로 바꾸고 자리를 승계 대기 자리로 둔 뒤 OfferExpired를 outbox에 저장한다. 그 eventId를 돌려준다.
   */
  @Transactional(propagation = Propagation.MANDATORY)
  public UUID releaseSuccession(
      Long reservationId, Long slotId, Long waitlistId, CloseReason reason) {
    // 승계 HELD의 대기는 항상 OFFERED다(정합성 쿼리 ③). 0행이면 데이터가 어긋난 것이라 전부 롤백한다
    if (waitlistId == null || waitlists.expireOfferIfOffered(waitlistId) == 0) {
      log.error(
          "succession release waitlist not offered reservationId={} waitlistId={} reason={}",
          reservationId,
          waitlistId,
          reason);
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
        reason.name(),
        eventIdText);
    history.record(
        HistoryTargetType.WAITLIST,
        waitlistId,
        WaitlistStatus.OFFERED,
        WaitlistStatus.OFFER_EXPIRED,
        reason.name(),
        eventIdText);
    return eventId;
  }
}
