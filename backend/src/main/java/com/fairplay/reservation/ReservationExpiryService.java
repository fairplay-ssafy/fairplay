package com.fairplay.reservation;

import com.fairplay.global.error.BusinessException;
import com.fairplay.global.error.ErrorCode;
import com.fairplay.global.history.StatusHistoryRecorder;
import com.fairplay.global.history.domain.HistoryTargetType;
import com.fairplay.reservation.domain.ReservationStatus;
import com.fairplay.slot.SlotRepository;
import com.fairplay.user.UserRepository;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** 예약 상태·자리 반환·이력의 원자 처리를 위해 각 도메인 Repository를 한 Service에서 사용한다. */
@Service
@RequiredArgsConstructor
public class ReservationExpiryService {
  private final ReservationRepository reservations;
  private final UserRepository users;
  private final SlotRepository slots;
  private final StatusHistoryRecorder history;

  @Transactional(readOnly = true)
  public List<Long> findDueIds() {
    return reservations.findExpiredNormalIds();
  }

  /** Scheduler가 트랜잭션 밖에서 한 건씩 호출한다. 후보 조회 이후 바뀐 상태는 UPDATE에서 재검증한다. */
  @Transactional
  public void expire(Long reservationId) {
    var identity =
        reservations
            .findById(reservationId)
            .orElseThrow(() -> new BusinessException(ErrorCode.NOT_FOUND));
    // ADR 63·64: 첫 조회는 불변 식별자만 사용하고 users → slot → reservation 순서로 잠근다.
    users
        .findByIdForUpdate(identity.getUserId())
        .orElseThrow(() -> new BusinessException(ErrorCode.NOT_FOUND));
    slots
        .findByIdForUpdate(identity.getSlotId())
        .orElseThrow(() -> new BusinessException(ErrorCode.NOT_FOUND));
    if (reservations.expireNormalIfDue(reservationId) == 0)
      throw new BusinessException(ErrorCode.INVALID_STATE);
    if (slots.increaseRemaining(identity.getSlotId()) == 0)
      throw new BusinessException(ErrorCode.INTERNAL_ERROR);
    history.record(
        HistoryTargetType.RESERVATION,
        reservationId,
        ReservationStatus.HELD,
        ReservationStatus.EXPIRED,
        "TIMEOUT");
  }
}
