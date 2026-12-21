package com.fairplay.reservation;

import com.fairplay.global.error.BusinessException;
import com.fairplay.global.error.ErrorCode;
import com.fairplay.global.history.StatusHistoryRecorder;
import com.fairplay.global.history.domain.HistoryTargetType;
import com.fairplay.reservation.domain.Reservation;
import com.fairplay.reservation.domain.ReservationStatus;
import com.fairplay.reservation.dto.HoldResult;
import com.fairplay.reservation.dto.ReservationResponse;
import com.fairplay.reservation.dto.SlotFullData;
import com.fairplay.slot.SlotRepository;
import com.fairplay.slot.domain.Slot;
import com.fairplay.user.UserRepository;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 임시 예약(HOLD) 생성.
 *
 * <p>사용자 행 잠금, 자리 차감, 예약 생성, 이력 저장이 한 트랜잭션에서 정해진 순서로 일어나야 한다. 순서를 한눈에 볼 수 있게 user·slot
 * 도메인의 Service를 거치지 않고 여기서 Repository를 직접 부른다.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class ReservationService {

  private final UserRepository userRepository;
  private final SlotRepository slotRepository;
  private final ReservationRepository reservationRepository;
  private final HeldReservationInserter heldReservationInserter;
  private final StatusHistoryRecorder statusHistoryRecorder;

  /** 슬롯의 자리를 임시로 잡는다. 이 슬롯에 이미 내 활성 예약이 있으면 새로 만들지 않고 그 예약을 돌려준다. */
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

    // 5. 예약 생성. 결제 기한은 DB가 계산하므로 저장된 행을 다시 읽는다.
    Long reservationId = heldReservationInserter.insert(userId, slotId);
    Reservation reservation = reservationRepository.findById(reservationId).orElseThrow();

    // 6. 상태 이력 (생성이라 from은 null)
    statusHistoryRecorder.record(
        HistoryTargetType.RESERVATION, reservationId, null, ReservationStatus.HELD, null);

    log.info("reservation held reservationId={} slotId={}", reservationId, slotId);
    return new HoldResult(true, ReservationResponse.of(reservation, amount));
  }
}
