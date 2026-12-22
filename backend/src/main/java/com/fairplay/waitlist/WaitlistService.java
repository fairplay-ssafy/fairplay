package com.fairplay.waitlist;

import com.fairplay.global.error.BusinessException;
import com.fairplay.global.error.ErrorCode;
import com.fairplay.global.history.StatusHistoryRecorder;
import com.fairplay.global.history.domain.HistoryTargetType;
import com.fairplay.reservation.ReservationRepository;
import com.fairplay.slot.SlotRepository;
import com.fairplay.slot.domain.Slot;
import com.fairplay.user.UserRepository;
import com.fairplay.waitlist.domain.Waitlist;
import com.fairplay.waitlist.domain.WaitlistStatus;
import com.fairplay.waitlist.dto.WaitlistResponse;
import java.util.List;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 대기 등록과 취소.
 *
 * <p>사용자·슬롯 행 잠금, 제한 검사, 대기 생성, 이력 저장이 한 트랜잭션에서 정해진 순서로 일어나야 한다. 순서를 한눈에 볼 수 있게
 * user·slot·reservation 도메인의 Service를 거치지 않고 여기서 Repository를 직접 부른다.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class WaitlistService {

  /** 한 사람이 동시에 가질 수 있는 활성 대기 수. 내 대기 목록의 limit도 이 값이다. */
  static final int MAX_ACTIVE_WAITLISTS = 3;

  private final UserRepository userRepository;
  private final SlotRepository slotRepository;
  private final ReservationRepository reservationRepository;
  private final WaitlistRepository waitlistRepository;
  private final StatusHistoryRecorder statusHistoryRecorder;

  /**
   * 마감된 슬롯에 대기를 등록하고 순번을 돌려준다.
   *
   * <p>users → slot 순서로 잠근 뒤에 일반 SELECT를 한다.
   *
   * <ul>
   *   <li>일반 SELECT가 먼저 나가면 REPEATABLE READ 스냅샷이 고정되어, 잠금을 기다리는 동안 커밋된 대기가 한도와 순번에서 빠진다.
   *   <li>slot을 잠그면 확인과 저장 사이에 자리가 열리지 않고, 같은 슬롯의 등록이 차례로 처리되어 순번이 겹치지 않는다.
   *   <li>교착을 피하려고 slot 행은 항상 waitlist 행보다 먼저 잠근다.
   * </ul>
   */
  @Transactional
  public WaitlistResponse register(Long userId, Long slotId) {
    // 1. 같은 사용자의 요청을 한 줄로 세운다. 반드시 첫 쿼리로 둔다.
    userRepository
        .findByIdForUpdate(userId)
        .orElseThrow(() -> new BusinessException(ErrorCode.UNAUTHORIZED));

    // 2. 같은 슬롯의 등록·예약·개방을 한 줄로 세운다. 첫 일반 SELECT보다 먼저 둔다.
    Slot slot =
        slotRepository
            .findByIdForUpdate(slotId)
            .orElseThrow(() -> new BusinessException(ErrorCode.NOT_FOUND));

    // 3. 이 슬롯에 이미 내 활성 대기나 활성 예약이 있음
    List<Waitlist> activeWaitlists = waitlistRepository.findActiveByUserId(userId);
    boolean alreadyWaiting =
        activeWaitlists.stream().anyMatch(waitlist -> waitlist.getSlotId().equals(slotId));
    if (alreadyWaiting || reservationRepository.findActive(userId, slotId).isPresent()) {
      throw new BusinessException(ErrorCode.WAITLIST_DUPLICATE);
    }

    // 4. 활성 대기 3건. 같은 날 예약 한도는 여기서 보지 않고 배정할 때 본다.
    if (activeWaitlists.size() >= MAX_ACTIVE_WAITLISTS) {
      throw new BusinessException(ErrorCode.WAITLIST_LIMIT_EXCEEDED);
    }

    // 5. 지난 슬롯·운영 중이 아닌 슬롯
    if (slotRepository.countOpen(slotId) == 0) {
      throw new BusinessException(ErrorCode.INVALID_STATE);
    }

    // 6. 바로 예약할 수 있는 자리가 있음. 승계 처리 중인 자리(pending_assignment)는 대기자 몫이라 등록을 막지 않는다.
    if (slot.getRemaining() > 0) {
      throw new BusinessException(ErrorCode.SLOT_AVAILABLE);
    }

    // 7. 대기 생성과 상태 이력 (생성이라 from은 null)
    Waitlist waitlist =
        waitlistRepository.save(Waitlist.builder().userId(userId).slotId(slotId).build());
    statusHistoryRecorder.record(
        HistoryTargetType.WAITLIST, waitlist.getId(), null, WaitlistStatus.WAITING, null);

    // 8. 순번은 저장하지 않고 계산한다.
    int ahead = waitlistRepository.countAhead(waitlist.getId());

    log.info("waitlist registered waitlistId={} slotId={}", waitlist.getId(), slotId);
    return WaitlistResponse.of(waitlist, ahead);
  }

  /**
   * 내 WAITING 대기를 취소한다. 없으면 404, 남의 대기면 상태와 상관없이 403, WAITING이 아니면 409다.
   *
   * <p>등록·배정과 같은 users → slot → 대기 행 순서로 잠근다 (이유는 adr/64-waitlist-cancel-lock-order.md).
   *
   * <ul>
   *   <li>취소의 UPDATE는 대기 행만 바꾸지만, status가 바뀌며 생성 컬럼 active_flag와 그것을 포함한 인덱스가 다시 쓰여 부모 행
   *       users·slot에 S 잠금을 잡는다(동시성 테스트 실측). 잠그지 않으면 slot → 대기 행 순서로 잠그는 배정과 교착이 생긴다.
   *       그래서 users·slot을 먼저 X 잠금으로 잡아 같은 순서를 지킨다.
   *   <li>users를 첫 쿼리로 잠그므로 같은 사용자의 등록과 차례로 처리되고, 대기 행의 일반 읽기는 그 뒤에 스냅샷을 만든다.
   *   <li>대기 행은 잠그지 않고 읽는다. user_id·slot_id는 바뀌지 않아 그 값으로 404·403을 판정하고 slot을 찾아도 정확하다.
   *   <li>상태는 읽은 값이 아니라 조건부 UPDATE가 최신 커밋 값으로 판정한다. 배정(#70)이 먼저 OFFERED로 바꾸면 0행이라 409다.
   * </ul>
   */
  @Transactional
  public void cancel(Long userId, Long waitlistId) {
    // 1. 같은 사용자의 등록·취소를 한 줄로 세운다. 반드시 첫 쿼리로 둔다.
    userRepository
        .findByIdForUpdate(userId)
        .orElseThrow(() -> new BusinessException(ErrorCode.UNAUTHORIZED));

    // 2. 대기 행은 잠그지 않고 읽는다. 소유자가 아니면 상태와 상관없이 403
    Waitlist waitlist =
        waitlistRepository
            .findById(waitlistId)
            .orElseThrow(() -> new BusinessException(ErrorCode.NOT_FOUND));
    if (!waitlist.getUserId().equals(userId)) {
      throw new BusinessException(ErrorCode.FORBIDDEN);
    }

    // 3. 배정과 같은 순서로 slot을 대기 행보다 먼저 잠근다. FK라 slot 행은 항상 있다.
    slotRepository
        .findByIdForUpdate(waitlist.getSlotId())
        .orElseThrow(() -> new BusinessException(ErrorCode.NOT_FOUND));

    // 4. WAITING일 때만 CANCELLED로 바꾼다
    if (waitlistRepository.cancelIfWaiting(waitlistId, userId) == 0) {
      throw new BusinessException(ErrorCode.INVALID_STATE);
    }
    // CANCELLED가 되는 길은 사용자 취소 하나뿐이라 사유를 따로 남기지 않는다.
    statusHistoryRecorder.record(
        HistoryTargetType.WAITLIST,
        waitlistId,
        WaitlistStatus.WAITING,
        WaitlistStatus.CANCELLED,
        null);
    log.info("waitlist cancelled waitlistId={} userId={}", waitlistId, userId);
  }
}
