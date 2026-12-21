package com.fairplay.event;

import com.fairplay.event.domain.OutboxEvent;
import com.fairplay.event.domain.OutboxStatus;
import java.util.List;
import org.springframework.data.domain.Limit;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface OutboxRepository extends JpaRepository<OutboxEvent, Long> {

  /**
   * 발행할 이벤트를 id순으로 읽는다 (idx_outbox_poll).
   *
   * <p>"마지막으로 발행한 id 이후"로 읽지 않는다. id는 INSERT 때 정해지고 커밋 순서는 다를 수 있어서, 작은 id가 늦게 커밋되면 영영
   * 건너뛰게 된다.
   */
  List<OutboxEvent> findByStatusOrderByIdAsc(OutboxStatus status, Limit limit);

  /** 아직 PENDING일 때만 발행 완료로 바꾼다. 발행 시각은 DB 시각이다. */
  @Modifying(clearAutomatically = true)
  @Query(
      value =
          "UPDATE outbox SET status = 'PUBLISHED', published_at = NOW(6) "
              + "WHERE id = :id AND status = 'PENDING'",
      nativeQuery = true)
  int markPublished(@Param("id") Long id);

  /** 아직 PENDING일 때만 실패를 기록한다. 상태는 PENDING 그대로라 다음 주기에 다시 발행한다. */
  @Modifying(clearAutomatically = true)
  @Query(
      "UPDATE OutboxEvent e SET e.attemptCount = e.attemptCount + 1, e.lastError = :lastError "
          + "WHERE e.id = :id AND e.status = PENDING")
  int markFailed(@Param("id") Long id, @Param("lastError") String lastError);
}
