package com.fairplay.waitlist;

import com.fairplay.waitlist.domain.Waitlist;
import java.util.List;
import java.util.Optional;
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

  /** 대기 행의 id와 대기한 사람. 승계 배정에서 엔티티 대신 읽는다. */
  interface QueueEntry {
    Long getId();

    Long getUserId();
  }

  /**
   * 이 슬롯의 WAITING 대기를 순번 순서로 잠그지 않고 읽는다. 승계 배정이 잠글 사용자 행을 정하는 데만 쓴다.
   *
   * <p>잠금 전에 읽은 값이라 그 뒤 바뀔 수 있다. 실제 1순위는 slot을 잠근 뒤 {@link #findFirstWaitingForUpdate}로 다시 고른다.
   */
  @Query(
      value =
          "SELECT id AS id, user_id AS userId FROM waitlist "
              + "WHERE slot_id = :slotId AND status = 'WAITING' ORDER BY created_at, id",
      nativeQuery = true)
  List<QueueEntry> findWaitingQueue(@Param("slotId") Long slotId);

  /**
   * 이 슬롯의 1순위 WAITING 대기를 FOR UPDATE로 잠그며 고른다 (docs/erd.md "1순위 찾기"). slot 행을 잠근 뒤에 부른다.
   *
   * <p>잠금 읽기라 트랜잭션 스냅샷이 아니라 최신 커밋 값을 본다. 커밋 전인 대기 취소가 있으면 끝날 때까지 기다렸다가 다음 순번을 고른다.
   */
  @Query(
      value =
          "SELECT id AS id, user_id AS userId FROM waitlist "
              + "WHERE slot_id = :slotId AND status = 'WAITING' "
              + "ORDER BY created_at, id LIMIT 1 FOR UPDATE",
      nativeQuery = true)
  Optional<QueueEntry> findFirstWaitingForUpdate(@Param("slotId") Long slotId);

  /** WAITING 대기를 OFFERED로 바꾼다. 시각은 DB의 NOW(6)이다. 0이면 이미 WAITING이 아니다. */
  @Modifying(clearAutomatically = true)
  @Query(
      value =
          "UPDATE waitlist SET status = 'OFFERED', offered_at = NOW(6) "
              + "WHERE id = :waitlistId AND status = 'WAITING'",
      nativeQuery = true)
  int offerIfWaiting(@Param("waitlistId") Long waitlistId);

  /** 같은 날 예약 한도에 걸린 WAITING 대기를 SKIPPED_LIMIT로 끝낸다. 0이면 이미 WAITING이 아니다. */
  @Modifying(clearAutomatically = true)
  @Query(
      value =
          "UPDATE waitlist SET status = 'SKIPPED_LIMIT', closed_at = NOW(6) "
              + "WHERE id = :waitlistId AND status = 'WAITING'",
      nativeQuery = true)
  int skipLimitIfWaiting(@Param("waitlistId") Long waitlistId);

  /** 승계 예약이 만료된 OFFERED 대기를 OFFER_EXPIRED로 끝낸다. 시각은 DB의 NOW(6)이다. 0이면 이미 OFFERED가 아니다. */
  @Modifying(clearAutomatically = true)
  @Query(
      value =
          "UPDATE waitlist SET status = 'OFFER_EXPIRED', closed_at = NOW(6) "
              + "WHERE id = :waitlistId AND status = 'OFFERED'",
      nativeQuery = true)
  int expireOfferIfOffered(@Param("waitlistId") Long waitlistId);
}
