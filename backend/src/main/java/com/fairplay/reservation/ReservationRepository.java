package com.fairplay.reservation;

import com.fairplay.reservation.domain.Reservation;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface ReservationRepository extends JpaRepository<Reservation, Long> {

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

  /** 마감 안내에 쓰는 현재 대기 인원. */
  @Query(
      value = "SELECT COUNT(*) FROM waitlist WHERE slot_id = :slotId AND status = 'WAITING'",
      nativeQuery = true)
  int countWaiting(@Param("slotId") Long slotId);
}
