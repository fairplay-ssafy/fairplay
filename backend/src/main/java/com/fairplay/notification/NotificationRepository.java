package com.fairplay.notification;

import com.fairplay.notification.domain.Notification;
import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface NotificationRepository extends JpaRepository<Notification, Long> {

  /** 내 알림 전체. 최신순이고, 만든 시각이 같으면 id가 큰 것이 먼저다. MVP라 페이징이 없다. */
  @Query(
      "SELECT n FROM Notification n WHERE n.userId = :userId ORDER BY n.createdAt DESC, n.id DESC")
  List<Notification> findAllByUserId(@Param("userId") Long userId);

  /**
   * after(마지막으로 받은 알림 id)보다 id가 큰 내 알림. 정렬은 {@link #findAllByUserId}와 같다.
   *
   * <p><b>한계:</b> id는 INSERT 때 정해지고 커밋 순서와 다를 수 있다. id가 작은 알림이 더 늦게 커밋되면, 그 사이에 id가 큰 알림을 이미 받은
   * 클라이언트는 다음 polling에서 그 알림을 받지 못한다. 프론트가 알림함 진입·탭 복귀 때 after 없이 전체를 다시 받아 회복한다 (#75 계획 "사람이
   * 정할 것" 1).
   */
  @Query(
      "SELECT n FROM Notification n WHERE n.userId = :userId AND n.id > :after "
          + "ORDER BY n.createdAt DESC, n.id DESC")
  List<Notification> findAllByUserIdAfter(@Param("userId") Long userId, @Param("after") Long after);

  /** 안 읽은 알림 수. 헤더 종 배지에 쓴다 (idx_notification_user_status). */
  @Query("SELECT COUNT(n) FROM Notification n WHERE n.userId = :userId AND n.status = UNREAD")
  long countUnread(@Param("userId") Long userId);

  /**
   * 안 읽은 알림 1건을 읽음으로 바꾼다. 이미 읽었으면 0행이고 처음 read_at을 그대로 둔다.
   *
   * <p>user_id 조건은 소유자 검사가 빠져도 남의 알림을 바꾸지 못하게 하는 안전장치다. 시각은 DB의 NOW(6)으로 정한다.
   */
  @Modifying(clearAutomatically = true)
  @Query(
      value =
          "UPDATE notification SET status = 'READ', read_at = NOW(6) "
              + "WHERE id = :notificationId AND user_id = :userId AND status = 'UNREAD'",
      nativeQuery = true)
  int readIfUnread(@Param("notificationId") Long notificationId, @Param("userId") Long userId);

  /** 그때 안 읽은 내 알림을 모두 읽음으로 바꾼다. 이미 읽은 알림의 read_at은 바꾸지 않는다. */
  @Modifying(clearAutomatically = true)
  @Query(
      value =
          "UPDATE notification SET status = 'READ', read_at = NOW(6) "
              + "WHERE user_id = :userId AND status = 'UNREAD'",
      nativeQuery = true)
  int readAllUnread(@Param("userId") Long userId);
}
