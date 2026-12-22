package com.fairplay.slot;

import com.fairplay.slot.domain.Slot;
import jakarta.persistence.LockModeType;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface SlotRepository extends JpaRepository<Slot, Long> {

  /** 일반 임시 예약 만료로 생긴 자리를 정원 범위 안에서 반환한다. */
  @Modifying(clearAutomatically = true)
  @Query(
      "UPDATE Slot s SET s.remaining = s.remaining + 1 WHERE s.id = :slotId AND s.remaining + s.pendingAssignment < s.capacity")
  int increaseRemaining(@Param("slotId") Long slotId);

  /**
   * 슬롯 행을 SELECT … FOR UPDATE로 잠근다. 읽은 값은 판정에만 쓰고, 자리 수는 조건부 UPDATE로 바꾼다.
   *
   * <p>교착을 피하려고 waitlist 행보다 먼저 잠근다. 잠금을 기다리는 동안 커밋된 변경을 뒤의 조회가 볼 수 있게, 트랜잭션의 첫 일반
   * SELECT보다 먼저 부른다.
   */
  @Lock(LockModeType.PESSIMISTIC_WRITE)
  @Query("SELECT s FROM Slot s WHERE s.id = :slotId")
  Optional<Slot> findByIdForUpdate(@Param("slotId") Long slotId);

  /** 운영 중이고 아직 시작하지 않은 슬롯이면 1, 아니면 0. 시작 여부는 DB 시각으로 판정한다. */
  @Query(
      value =
          "SELECT COUNT(*) FROM slot "
              + "WHERE id = :slotId AND status = 'ACTIVE' AND start_at > NOW(6)",
      nativeQuery = true)
  int countOpen(@Param("slotId") Long slotId);

  /** 남은 자리가 있을 때만 1을 뺀다. 0을 돌려주면 마감이다. */
  @Modifying(clearAutomatically = true)
  @Query("UPDATE Slot s SET s.remaining = s.remaining - 1 WHERE s.id = :slotId AND s.remaining > 0")
  int decreaseRemaining(@Param("slotId") Long slotId);

  /** 확정 예약 취소로 생긴 자리를 승계 대기 자리로 1 늘린다. 슬롯 행을 잠근 뒤에 부른다. */
  @Modifying(clearAutomatically = true)
  @Query("UPDATE Slot s SET s.pendingAssignment = s.pendingAssignment + 1 WHERE s.id = :slotId")
  int increasePendingAssignment(@Param("slotId") Long slotId);

  /** 승계 대기 자리 1개를 대기 1순위에게 넘겼다. 0보다 클 때만 1을 뺀다. 슬롯 행을 잠근 뒤에 부른다. */
  @Modifying(clearAutomatically = true)
  @Query(
      "UPDATE Slot s SET s.pendingAssignment = s.pendingAssignment - 1 "
          + "WHERE s.id = :slotId AND s.pendingAssignment > 0")
  int decreasePendingAssignment(@Param("slotId") Long slotId);

  /**
   * 배정할 대기자가 없어 승계 대기 자리 1개를 일반 예약 자리로 돌린다 (docs/erd.md "대기자 없음"). 0보다 클 때만 바꾼다. 슬롯 행을
   * 잠근 뒤에 부른다.
   */
  @Modifying(clearAutomatically = true)
  @Query(
      "UPDATE Slot s SET s.pendingAssignment = s.pendingAssignment - 1, "
          + "s.remaining = s.remaining + 1 "
          + "WHERE s.id = :slotId AND s.pendingAssignment > 0")
  int releasePendingToRemaining(@Param("slotId") Long slotId);
}
