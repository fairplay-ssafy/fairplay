package com.fairplay.waitlist;

import com.fairplay.waitlist.domain.Waitlist;
import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface WaitlistRepository extends JpaRepository<Waitlist, Long> {

  @Modifying(clearAutomatically = true)
  @Query(
      value =
          "UPDATE waitlist SET status = 'ASSIGNED', closed_at = NOW(6) WHERE id = :id AND user_id = :userId AND status = 'OFFERED'",
      nativeQuery = true)
  int assignIfOffered(@Param("id") Long id, @Param("userId") Long userId);

  /** 내 활성 대기(WAITING·OFFERED). 1인 한도 때문에 많아야 3건이다. 등록 검사에서는 사용자 행을 잠근 뒤에 부른다. */
  @Query("SELECT w FROM Waitlist w WHERE w.userId = :userId AND w.status IN (WAITING, OFFERED)")
  List<Waitlist> findActiveByUserId(@Param("userId") Long userId);

  /** 같은 슬롯의 WAITING 중 이 대기보다 앞선 수. 등록 시각이 같으면 id 순이다. */
  @Query(
      value =
          "SELECT COUNT(*) FROM waitlist w JOIN waitlist me ON me.id = :waitlistId "
              + "WHERE w.slot_id = me.slot_id AND w.status = 'WAITING' "
              + "AND (w.created_at < me.created_at "
              + "OR (w.created_at = me.created_at AND w.id < me.id))",
      nativeQuery = true)
  int countAhead(@Param("waitlistId") Long waitlistId);

  /**
   * 내 WAITING 대기를 CANCELLED로 바꾼다. 바뀐 행 수를 돌려주며 0이면 이미 WAITING이 아니다.
   *
   * <p>user_id 조건은 소유자 검사가 빠져도 남의 대기를 바꾸지 못하게 하는 안전장치다. 시각은 DB의 NOW(6)으로 정한다.
   */
  @Modifying(clearAutomatically = true)
  @Query(
      value =
          "UPDATE waitlist SET status = 'CANCELLED', closed_at = NOW(6) "
              + "WHERE id = :waitlistId AND user_id = :userId AND status = 'WAITING'",
      nativeQuery = true)
  int cancelIfWaiting(@Param("waitlistId") Long waitlistId, @Param("userId") Long userId);
}
