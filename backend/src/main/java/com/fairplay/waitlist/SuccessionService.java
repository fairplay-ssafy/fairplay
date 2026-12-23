package com.fairplay.waitlist;

import com.fairplay.global.history.StatusHistoryRecorder;
import com.fairplay.global.history.domain.HistoryTargetType;
import com.fairplay.notification.NotificationRecorder;
import com.fairplay.reservation.HeldReservationInserter;
import com.fairplay.reservation.ReservationRepository;
import com.fairplay.reservation.domain.Reservation;
import com.fairplay.reservation.domain.ReservationStatus;
import com.fairplay.reservation.domain.ReservationType;
import com.fairplay.slot.SlotRepository;
import com.fairplay.slot.domain.Slot;
import com.fairplay.user.UserRepository;
import com.fairplay.waitlist.WaitlistRepository.QueueEntry;
import com.fairplay.waitlist.domain.WaitlistStatus;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.SortedSet;
import java.util.TreeSet;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * 비어 있는 승계 대기 자리(pending_assignment)를 대기 1순위에게 임시 배정한다 (docs/erd.md "1순위 찾기", docs/events.md).
 *
 * <p>사용자·슬롯 행 잠금, 1순위 선택, 대기·예약 상태 변경, 자리 수 변경, 이력·알림 저장이 한 트랜잭션에서 정해진 순서로 일어나야 한다. 순서를
 * 한눈에 볼 수 있게 user·slot·reservation·notification 도메인의 Service를 거치지 않고 여기서 Repository와 기록기를 직접
 * 부른다.
 *
 * <p><b>잠금 순서</b>는 대기 등록·대기 취소·임시 예약·확정 취소와 같은 users → slot → 대기 행이다 (adr/63, adr/64). 대기 UPDATE,
 * 예약 INSERT, 알림 INSERT는 FK 검사로 그 사람의 users 행에 공유 잠금을 걸기 때문에, slot을 잠근 뒤에는 미리 잠그지 않은 users 행을
 * 건드리지 않는다.
 *
 * <ol>
 *   <li>잠그지 않고 이 슬롯의 WAITING 대기열을 읽어 잠글 사용자를 정한다.
 *   <li>그 사용자 전원(과 알림을 받을 다른 사람)의 users 행을 id 오름차순으로 FOR UPDATE.
 *   <li>slot 행 FOR UPDATE.
 *   <li>1순위를 FOR UPDATE로 다시 고른다. 미리 잠그지 않은 사람이면 {@link CandidateNotLockedException}으로 전부 롤백하고 재시도에
 *       맡긴다.
 * </ol>
 *
 * <p>REPEATABLE READ 스냅샷은 트랜잭션의 첫 일반 SELECT에서 고정된다. 실제로는 1번보다 앞서 호출 쪽(assignAfterCancel·
 * assignAfterOfferExpired)이 원인 예약을 잠그지 않고 읽을 때 고정된다. 그래서 잠근 뒤의 판정(1순위, 같은 날 한도)은 모두 잠금 읽기나
 * 조건부 UPDATE로 한다.
 *
 * <p>이벤트 처리기({@code InboxService}) 트랜잭션에 참여만 한다. 예외를 던지면 inbox 기록까지 롤백되어 다시 처리된다.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class SuccessionService {

  /** 대기자가 없어 자리를 일반 예약으로 연 이력의 reason (docs/events.md "WaitlistExhausted"). */
  private static final String REASON_WAITLIST_EXHAUSTED = "WAITLIST_EXHAUSTED";

  private final UserRepository userRepository;
  private final SlotRepository slotRepository;
  private final ReservationRepository reservationRepository;
  private final HeldReservationInserter heldReservationInserter;
  private final WaitlistRepository waitlistRepository;
  private final StatusHistoryRecorder statusHistoryRecorder;
  private final NotificationRecorder notificationRecorder;

  /**
   * 확정 취소(ReservationCancelled)로 생긴 자리를 1순위에게 배정하고, 배정했으면 취소한 사람에게 HANDED_OVER 알림을 남긴다. 대기자가
   * 없으면 자리를 일반 예약으로 열고 HANDED_OVER 알림은 남기지 않는다.
   *
   * @param eventId 원인 이벤트. 이력의 event_id로 남는다
   * @param slotId 이벤트의 slotId
   * @param cancelledReservationId 취소된 원래 예약
   */
  @Transactional(propagation = Propagation.MANDATORY)
  public void assignAfterCancel(UUID eventId, Long slotId, Long cancelledReservationId) {
    // 취소된 예약의 user_id·slot_id는 바뀌지 않아 잠그지 않고 읽어도 정확하다
    Reservation cancelled =
        reservationRepository
            .findById(cancelledReservationId)
            .orElseThrow(
                () ->
                    new IllegalStateException(
                        "cancelled reservation not found reservationId=" + cancelledReservationId));
    if (!cancelled.getSlotId().equals(slotId)) {
      throw new IllegalStateException(
          "event slotId does not match reservation slotId="
              + slotId
              + " reservationSlotId="
              + cancelled.getSlotId()
              + " reservationId="
              + cancelledReservationId);
    }

    // HANDED_OVER 알림 INSERT가 취소한 사람의 users 행을 잠그므로 그 사람도 slot보다 먼저 잠근다
    Optional<Long> successionId =
        assignNext(eventId, slotId, List.of(cancelled.getUserId()), cancelledReservationId);
    successionId.ifPresent(id -> notificationRecorder.recordHandedOver(cancelledReservationId));
  }

  /**
   * 승계 예약 만료·배정 포기(OfferExpired)로 생긴 자리를 다음 순번에게 배정한다 (docs/events.md OfferExpired). 만료된 사람에게는 이
   * 처리에서 알림을 남기지 않고(OFFER_EXPIRED 알림은 만료 트랜잭션이 남겼다) HANDED_OVER 알림도 없다. 대기자가 없으면 자리를 일반 예약으로
   * 연다.
   *
   * <p>이벤트 값이 예약과 맞지 않으면(슬롯·대기 불일치, 승계 예약이 아님, 아직 EXPIRED가 아님) 예외로 전부 롤백한다.
   *
   * @param eventId 원인 이벤트. 이력의 event_id로 남는다
   * @param slotId 이벤트의 slotId
   * @param expiredReservationId 만료·포기된 승계 예약
   * @param waitlistId 이벤트의 waitlistId. 만료된 예약의 대기와 같아야 한다
   */
  @Transactional(propagation = Propagation.MANDATORY)
  public void assignAfterOfferExpired(
      UUID eventId, Long slotId, Long expiredReservationId, Long waitlistId) {
    // 만료된 예약의 user_id·slot_id·type·waitlist_id는 바뀌지 않고, EXPIRED는 끝 상태라 잠그지 않고 읽어도 정확하다.
    // 이 트랜잭션의 첫 일반 SELECT라 여기서 스냅샷이 고정된다. 만료 트랜잭션은 이벤트 발행 전에 커밋됐으므로 보인다.
    Reservation expired =
        reservationRepository
            .findById(expiredReservationId)
            .orElseThrow(
                () ->
                    new IllegalStateException(
                        "expired reservation not found reservationId=" + expiredReservationId));
    if (!expired.getSlotId().equals(slotId)
        || expired.getType() != ReservationType.SUCCESSION
        || !waitlistId.equals(expired.getWaitlistId())
        || expired.getStatus() != ReservationStatus.EXPIRED) {
      throw new IllegalStateException(
          "event does not match expired reservation slotId="
              + slotId
              + " waitlistId="
              + waitlistId
              + " reservationId="
              + expiredReservationId
              + " reservationSlotId="
              + expired.getSlotId()
              + " reservationType="
              + expired.getType()
              + " reservationWaitlistId="
              + expired.getWaitlistId()
              + " reservationStatus="
              + expired.getStatus());
    }

    // 배정받을 사람 말고는 users 행을 건드리는 사람이 없다
    assignNext(eventId, slotId, List.of(), expiredReservationId);
  }

  /**
   * 이 슬롯의 승계 대기 자리 1개를 다음 순번에게 배정하고 새 승계 예약 id를 돌려준다. 대기자가 없으면 자리를
   * 일반 예약으로 열고 빈 값을 돌려준다.
   *
   * <p>승계 만료(#71)도 이 메서드로 다음 순번에게 넘긴다. 배정 말고도 users 행을 건드리는 사람(알림을 받는 취소자 등)이 있으면
   * otherUserIds로 넘겨 함께 먼저 잠근다.
   *
   * @param causeId 로그에 남길 원인 예약 id
   */
  Optional<Long> assignNext(
      UUID eventId, Long slotId, Collection<Long> otherUserIds, Long causeId) {
    // 1. 잠그지 않고 대기열을 읽어 잠글 사람을 정한다. 스냅샷은 호출 쪽의 첫 일반 SELECT(원인 예약 조회)에서 이미 고정됐다.
    List<QueueEntry> queue = waitlistRepository.findWaitingQueue(slotId);
    SortedSet<Long> lockedUserIds = new TreeSet<>(otherUserIds);
    queue.forEach(entry -> lockedUserIds.add(entry.getUserId()));

    // 2. users 행을 id 오름차순으로 잠근다. 두 배정이 같은 사람들을 잠글 때 순서가 같아 서로 엇갈리지 않는다.
    for (Long userId : lockedUserIds) {
      userRepository
          .findByIdForUpdate(userId)
          .orElseThrow(() -> new IllegalStateException("user not found userId=" + userId));
    }

    // 3. slot은 users 다음, 대기 행보다 먼저 잠근다
    Slot slot =
        slotRepository
            .findByIdForUpdate(slotId)
            .orElseThrow(() -> new IllegalStateException("slot not found slotId=" + slotId));

    // 4. 1순위를 잠금 읽기로 고른다. 같은 날 한도에 걸리면 SKIPPED_LIMIT로 넘기고 다음 순번을 본다.
    while (true) {
      Optional<QueueEntry> first = waitlistRepository.findFirstWaitingForUpdate(slotId);
      if (first.isEmpty()) {
        onWaitlistExhausted(eventId, slot, causeId);
        return Optional.empty();
      }
      Long waitlistId = first.get().getId();
      Long userId = first.get().getUserId();
      if (!lockedUserIds.contains(userId)) {
        // 잠근 뒤에 새로 등록한 대기자다. slot을 쥔 채 그 사람을 잠그지 않고 처음부터 다시 한다.
        log.info(
            "succession retry needed eventId={} slotId={} waitlistId={} userId={}",
            eventId,
            slotId,
            waitlistId,
            userId);
        throw new CandidateNotLockedException(slotId, waitlistId, userId);
      }

      if (reservationRepository.countActiveOnSameDateForShare(userId, slotId) > 0) {
        skipForDailyLimit(eventId, slotId, waitlistId, userId);
        continue;
      }
      return Optional.of(offer(eventId, slotId, waitlistId, userId));
    }
  }

  private void skipForDailyLimit(UUID eventId, Long slotId, Long waitlistId, Long userId) {
    // 대기 행을 잠근 뒤라 0행이면 프로그래밍 오류다
    if (waitlistRepository.skipLimitIfWaiting(waitlistId) == 0) {
      throw new IllegalStateException("waitlist not skipped waitlistId=" + waitlistId);
    }
    statusHistoryRecorder.record(
        HistoryTargetType.WAITLIST,
        waitlistId,
        WaitlistStatus.WAITING,
        WaitlistStatus.SKIPPED_LIMIT,
        null,
        eventId.toString());
    log.info(
        "waitlist skipped for daily limit eventId={} slotId={} waitlistId={} userId={}",
        eventId,
        slotId,
        waitlistId,
        userId);
  }

  private Long offer(UUID eventId, Long slotId, Long waitlistId, Long userId) {
    // 대기 행을 잠근 뒤라 0행이면 프로그래밍 오류다
    if (waitlistRepository.offerIfWaiting(waitlistId) == 0) {
      throw new IllegalStateException("waitlist not offered waitlistId=" + waitlistId);
    }
    Long reservationId = heldReservationInserter.insertSuccession(userId, slotId, waitlistId);
    // 취소·만료가 늘려 둔 자리다. 0이면 자리 수가 어긋난 것이라 롤백하고 재시도에 맡긴다
    if (slotRepository.decreasePendingAssignment(slotId) == 0) {
      throw new IllegalStateException("no pending assignment slotId=" + slotId);
    }

    String eventIdText = eventId.toString();
    statusHistoryRecorder.record(
        HistoryTargetType.WAITLIST,
        waitlistId,
        WaitlistStatus.WAITING,
        WaitlistStatus.OFFERED,
        null,
        eventIdText);
    statusHistoryRecorder.record(
        HistoryTargetType.RESERVATION,
        reservationId,
        null,
        ReservationStatus.HELD,
        null,
        eventIdText);
    notificationRecorder.recordOffered(reservationId);

    log.info(
        "succession offered eventId={} slotId={} waitlistId={} userId={} reservationId={}",
        eventId,
        slotId,
        waitlistId,
        userId,
        reservationId);
    return reservationId;
  }

  /**
   * 배정할 대기자가 없다. 승계 대기 자리 1개를 일반 예약 자리로 돌리고(pending_assignment - 1, remaining + 1) 슬롯 이력을 남긴다
   * (docs/erd.md "대기자 없음", docs/events.md "WaitlistExhausted"). WaitlistExhausted는 Kafka로 보내지 않고 알림도 없다.
   *
   * <p>지난 슬롯·운영 중지 슬롯도 똑같이 연다. 일반 예약 가능 여부는 임시 예약 쪽이 판정한다. 슬롯 상태는 바뀌지 않아 이력의 from·to는
   * 같은 값이다.
   *
   * @param slot 3번에서 잠근 슬롯. 상태 값만 쓰고 자리 수는 조건부 UPDATE로 바꾼다
   */
  private void onWaitlistExhausted(UUID eventId, Slot slot, Long causeId) {
    Long slotId = slot.getId();
    // 슬롯 행을 잠근 뒤라 0행이면 자리 수가 어긋난 것이다. 롤백하고 재시도에 맡긴다
    if (slotRepository.releasePendingToRemaining(slotId) == 0) {
      throw new IllegalStateException("no pending assignment to release slotId=" + slotId);
    }
    statusHistoryRecorder.record(
        HistoryTargetType.SLOT,
        slotId,
        slot.getStatus(),
        slot.getStatus(),
        REASON_WAITLIST_EXHAUSTED,
        eventId.toString());
    log.info(
        "succession waitlist exhausted, slot opened eventId={} slotId={} causeReservationId={}",
        eventId,
        slotId,
        causeId);
  }
}
