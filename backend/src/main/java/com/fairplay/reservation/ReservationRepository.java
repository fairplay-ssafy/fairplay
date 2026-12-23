package com.fairplay.reservation;

import com.fairplay.reservation.domain.Reservation;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface ReservationRepository extends JpaRepository<Reservation, Long> {

  /** 기한이 지난 HELD 예약(일반·승계)의 id. 만료 Scheduler가 한 건씩 처리한다 (docs/erd.md "만료 Scheduler"). */
  @Query(
      value =
          "SELECT id FROM reservation WHERE status = 'HELD' AND expires_at <= NOW(6) ORDER BY expires_at, id",
      nativeQuery = true)
  java.util.List<Long> findExpiredHeldIds();

  @Modifying(clearAutomatically = true)
  @Query(
      value =
          "UPDATE reservation SET status = 'EXPIRED', close_reason = 'TIMEOUT', closed_at = NOW(6) WHERE id = :id AND type = 'NORMAL' AND status = 'HELD' AND expires_at <= NOW(6)",
      nativeQuery = true)
  int expireNormalIfDue(@Param("id") Long id);

  /**
   * 기한이 지난 승계 HELD 예약을 EXPIRED(TIMEOUT)로 바꾼다. 상태·기한은 최신 커밋 값과 DB NOW(6)으로 판정한다. 0이면 이미 HELD가
   * 아니거나(결제 승인·무료 수락·포기) 기한 전이다.
   */
  @Modifying(clearAutomatically = true)
  @Query(
      value =
          "UPDATE reservation SET status = 'EXPIRED', close_reason = 'TIMEOUT', closed_at = NOW(6) WHERE id = :id AND type = 'SUCCESSION' AND status = 'HELD' AND expires_at <= NOW(6)",
      nativeQuery = true)
  int expireSuccessionIfDue(@Param("id") Long id);

  /**
   * 내 HELD 예약(일반·승계)을 기한 전일 때만 EXPIRED(ABANDONED)로 바꾼다 (docs/api-spec.md 5번 abandon). 바뀐 행 수를 돌려준다.
   *
   * <p>상태와 기한을 한 문장에서 최신 커밋 값과 DB NOW(6)으로 판정한다. 0이면 이미 HELD가 아니거나(확정·만료·포기) 기한이 지나 만료
   * Scheduler가 TIMEOUT으로 처리할 예약이다. user_id 조건은 소유자 검사가 빠져도 남의 예약을 바꾸지 못하게 하는 안전장치다.
   */
  @Modifying(clearAutomatically = true)
  @Query(
      value =
          "UPDATE reservation SET status = 'EXPIRED', close_reason = 'ABANDONED', closed_at = NOW(6) "
              + "WHERE id = :id AND user_id = :userId AND status = 'HELD' AND expires_at > NOW(6)",
      nativeQuery = true)
  int abandonIfHeld(@Param("id") Long id, @Param("userId") Long userId);

  @org.springframework.data.jpa.repository.Lock(jakarta.persistence.LockModeType.PESSIMISTIC_WRITE)
  @Query("SELECT r FROM Reservation r WHERE r.id = :id")
  Optional<Reservation> findByIdForUpdate(@Param("id") Long id);

  @org.springframework.data.jpa.repository.Modifying(clearAutomatically = true)
  @Query(
      value =
          "UPDATE reservation SET status = 'CONFIRMED', confirmed_at = NOW(6) WHERE id = :id AND status = 'HELD' AND expires_at > NOW(6)",
      nativeQuery = true)
  int confirmIfHeld(@Param("id") Long id);

  @Query(
      value = "SELECT COUNT(*) FROM reservation WHERE id = :id AND expires_at > NOW(6)",
      nativeQuery = true)
  int countBeforeExpiry(@Param("id") Long id);

  /** 이 슬롯의 내 활성 예약. uk_reservation_active 때문에 많아야 1건이다. */
  @Query(
      "SELECT r FROM Reservation r "
          + "WHERE r.userId = :userId AND r.slotId = :slotId AND r.status IN (HELD, CONFIRMED)")
  Optional<Reservation> findActive(@Param("userId") Long userId, @Param("slotId") Long slotId);

  /** 이 슬롯과 같은 날짜(slot_date)의 내 활성 예약 수. 사용자 행을 잠근 뒤에 부른다. */
  @Query(
      value =
          "SELECT COUNT(*) FROM reservation r "
              + "JOIN slot s ON s.id = r.slot_id "
              + "WHERE r.user_id = :userId AND r.status IN ('HELD', 'CONFIRMED') "
              + "AND s.slot_date = (SELECT slot_date FROM slot WHERE id = :slotId)",
      nativeQuery = true)
  int countActiveOnSameDate(@Param("userId") Long userId, @Param("slotId") Long slotId);

  /**
   * {@link #countActiveOnSameDate}와 같은 수를 잠금 읽기(예약 행 FOR SHARE)로 센다. 승계 배정이 사용자·슬롯 행을 잠근 뒤에 부른다.
   *
   * <p>승계 배정은 잠그기 전에 일반 SELECT로 대기열을 읽어 스냅샷이 그때 고정된다. 일반 SELECT로 세면 잠금을 기다리는 동안 커밋된 그
   * 사용자의 임시 예약을 놓친다. slot_date는 바뀌지 않아 slot은 잠그지 않는다.
   */
  @Query(
      value =
          "SELECT COUNT(*) FROM reservation r "
              + "JOIN slot s ON s.id = r.slot_id "
              + "WHERE r.user_id = :userId AND r.status IN ('HELD', 'CONFIRMED') "
              + "AND s.slot_date = (SELECT slot_date FROM slot WHERE id = :slotId) "
              + "FOR SHARE OF r",
      nativeQuery = true)
  int countActiveOnSameDateForShare(@Param("userId") Long userId, @Param("slotId") Long slotId);

  /** 마감 안내에 쓰는 현재 대기 인원. */
  @Query(
      value = "SELECT COUNT(*) FROM waitlist WHERE slot_id = :slotId AND status = 'WAITING'",
      nativeQuery = true)
  int countWaiting(@Param("slotId") Long slotId);

  /**
   * 내 CONFIRMED 예약을 이용 시작 deadlineMinutes분 전까지만 CANCELLED(USER_CANCEL)로 바꾼다. 바뀐 행 수를 돌려준다.
   *
   * <p>상태와 마감을 한 문장에서 DB 시각 NOW(6)으로 판정한다. 0이면 이미 CONFIRMED가 아니거나 마감이 지났다. user_id 조건은 소유자
   * 검사가 빠져도 남의 예약을 바꾸지 못하게 하는 안전장치다.
   */
  @Modifying(clearAutomatically = true)
  @Query(
      value =
          "UPDATE reservation r JOIN slot s ON s.id = r.slot_id "
              + "SET r.status = 'CANCELLED', r.closed_at = NOW(6), r.close_reason = 'USER_CANCEL' "
              + "WHERE r.id = :reservationId AND r.user_id = :userId AND r.status = 'CONFIRMED' "
              + "AND NOW(6) < s.start_at - INTERVAL :deadlineMinutes MINUTE",
      nativeQuery = true)
  int cancelIfConfirmedBeforeDeadline(
      @Param("reservationId") Long reservationId,
      @Param("userId") Long userId,
      @Param("deadlineMinutes") int deadlineMinutes);

  /**
   * 이 슬롯에 WAITING 대기가 있는지를 잠금 읽기(FOR SHARE)로 본다. 슬롯 행을 잠근 뒤에 부른다.
   *
   * <p>일반 SELECT는 트랜잭션 앞쪽에서 고정된 스냅샷을 읽어, 슬롯 잠금을 기다리는 동안 커밋된 대기 등록을 놓친다. 잠금 읽기는 최신
   * 커밋 값을 본다.
   *
   * <p>대신 {@code idx_waitlist_queue}에 다음 키까지 간격 잠금이 걸려, 이 취소가 커밋될 때까지 뒤쪽 슬롯의 대기 등록 INSERT가
   * 잠깐 기다릴 수 있다. 취소의 마지막 쿼리라 교착은 없다(adr/58-reservation-cancel-lock-and-handover.md).
   */
  default boolean existsWaitingForShare(Long slotId) {
    return waitingFlagForShare(slotId) == 1;
  }

  /** MySQL EXISTS는 0·1 정수라 boolean으로 바로 받지 못한다. {@link #existsWaitingForShare}로 부른다. */
  @Query(
      value =
          "SELECT EXISTS (SELECT 1 FROM waitlist "
              + "WHERE slot_id = :slotId AND status = 'WAITING' LIMIT 1 FOR SHARE)",
      nativeQuery = true)
  int waitingFlagForShare(@Param("slotId") Long slotId);
}
