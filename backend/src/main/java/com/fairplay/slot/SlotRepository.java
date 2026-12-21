package com.fairplay.slot;

import com.fairplay.slot.domain.Slot;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface SlotRepository extends JpaRepository<Slot, Long> {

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
}
