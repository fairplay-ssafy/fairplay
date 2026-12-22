package com.fairplay.notification;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fairplay.TestcontainersConfiguration;
import com.fairplay.global.error.BusinessException;
import com.fairplay.global.error.ErrorCode;
import com.fairplay.notification.dto.NotificationListResponse;
import com.fairplay.notification.dto.NotificationResponse;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.util.Map;
import java.util.TimeZone;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;

/** 커밋된 결과를 JDBC로 다시 읽어 확인하므로 테스트 메서드에 @Transactional을 붙이지 않는다. */
@SpringBootTest
@Import(TestcontainersConfiguration.class)
class NotificationServiceIntegrationTest {

  private static final Long MISSING_NOTIFICATION_ID = 999_999_999L;
  private static final LocalDateTime ALREADY_READ_AT = LocalDateTime.of(2026, 12, 22, 9, 0, 0);

  @Autowired NotificationService notificationService;
  @Autowired JdbcTemplate jdbcTemplate;

  private Long userId;
  private Long otherUserId;

  @BeforeEach
  void setUp() {
    cleanUp();
    otherUserId = insertUser("noti-list-other@example.com");
    userId = insertUser("noti-list-owner@example.com");
  }

  /** 컨텍스트를 함께 쓰는 다른 테스트가 users를 지울 수 있게 남기지 않는다. */
  @AfterEach
  void cleanUp() {
    jdbcTemplate.update("DELETE FROM notification");
    jdbcTemplate.update("DELETE FROM users WHERE email LIKE 'noti-list-%'");
  }

  @Test
  @DisplayName("after 없이 조회하면 내 알림만 최신순으로 주고, 만든 시각이 같으면 id가 큰 것이 먼저다")
  void listsOnlyMineNewestFirst() {
    Long oldest = insertNotification(userId, "2026-12-22 10:00:00", false);
    Long sameTimeFirst = insertNotification(userId, "2026-12-22 11:00:00", true);
    Long sameTimeSecond = insertNotification(userId, "2026-12-22 11:00:00", false);
    insertNotification(otherUserId, "2026-12-22 12:00:00", false);

    NotificationListResponse response = notificationService.getMyNotifications(userId, null);

    assertThat(response.items())
        .extracting(NotificationResponse::notificationId)
        .containsExactly(sameTimeSecond, sameTimeFirst, oldest);
    assertThat(response.unreadCount()).isEqualTo(2);
  }

  @Test
  @DisplayName("알림 1건의 필드를 저장한 값 그대로 주고 createdAt에 +09:00을 붙인다")
  void mapsFields() {
    Long notificationId = insertNotification(userId, "2026-12-22 21:30:15.123456", false);

    NotificationResponse item = notificationService.getMyNotifications(userId, null).items().get(0);

    assertThat(item.notificationId()).isEqualTo(notificationId);
    assertThat(item.type()).hasToString("HANDED_OVER");
    assertThat(item.title()).isEqualTo("다음 대기자에게 넘어갔어요");
    assertThat(item.body()).isEqualTo("테스트 시설 · 12/23 (수) 10:00");
    assertThat(item.reservationId()).isNull();
    assertThat(item.read()).isFalse();
    assertThat(item.createdAt())
        .isEqualTo(OffsetDateTime.parse("2026-12-22T21:30:15.123456+09:00"));
  }

  @ParameterizedTest
  @ValueSource(strings = {"UTC", "America/New_York"})
  @DisplayName("JVM 시간대가 서울이 아니어도 createdAt은 저장한 서울 시각에 +09:00을 붙인 값이다")
  void mapsCreatedAtRegardlessOfJvmTimeZone(String jvmTimeZone) {
    insertNotification(userId, "2026-12-22 21:30:15.123456", false);
    TimeZone original = TimeZone.getDefault();
    try {
      TimeZone.setDefault(TimeZone.getTimeZone(jvmTimeZone));

      NotificationResponse item =
          notificationService.getMyNotifications(userId, null).items().get(0);

      assertThat(item.createdAt())
          .isEqualTo(OffsetDateTime.parse("2026-12-22T21:30:15.123456+09:00"));
    } finally {
      TimeZone.setDefault(original);
    }
  }

  @Test
  @DisplayName("after를 주면 그보다 id가 큰 내 알림만 주고, 안 읽은 수는 after와 상관없이 전체 수다")
  void listsOnlyAfter() {
    Long first = insertNotification(userId, "2026-12-22 10:00:00", false);
    Long second = insertNotification(userId, "2026-12-22 10:00:10", false);
    Long third = insertNotification(userId, "2026-12-22 10:00:20", true);
    insertNotification(otherUserId, "2026-12-22 10:00:30", false);

    NotificationListResponse response = notificationService.getMyNotifications(userId, first);

    assertThat(response.items())
        .extracting(NotificationResponse::notificationId)
        .containsExactly(third, second);
    assertThat(response.unreadCount()).isEqualTo(2);
  }

  @Test
  @DisplayName("after가 마지막 알림 id면 빈 목록을 준다")
  void listsNothingAfterLatest() {
    Long latest = insertNotification(userId, "2026-12-22 10:00:00", false);

    NotificationListResponse response = notificationService.getMyNotifications(userId, latest);

    assertThat(response.items()).isEmpty();
    assertThat(response.unreadCount()).isEqualTo(1);
  }

  @Test
  @DisplayName("안 읽은 내 알림을 읽음 처리하면 READ가 되고 DB 시각으로 read_at이 남는다")
  void readsUnread() {
    Long notificationId = insertNotification(userId, "2026-12-22 10:00:00", false);

    notificationService.read(userId, notificationId);

    Map<String, Object> row = row(notificationId);
    assertThat(row.get("status")).isEqualTo("READ");
    assertThat(row.get("read_at")).isNotNull();
    assertThat(notificationService.getMyNotifications(userId, null).items().get(0).read()).isTrue();
    assertThat(notificationService.getMyNotifications(userId, null).unreadCount()).isZero();
  }

  @Test
  @DisplayName("이미 읽은 알림을 다시 읽음 처리해도 오류 없이 처음 read_at을 그대로 둔다")
  void readTwiceKeepsReadAt() {
    Long notificationId = insertNotification(userId, "2026-12-22 10:00:00", true);

    notificationService.read(userId, notificationId);

    assertThat(row(notificationId).get("status")).isEqualTo("READ");
    assertThat(readAt(notificationId)).isEqualTo(ALREADY_READ_AT);
  }

  @Test
  @DisplayName("남의 알림을 읽음 처리하면 403 FORBIDDEN이고 그 알림은 안 읽은 채로 남는다")
  void rejectsOthersNotification() {
    Long othersNotification = insertNotification(otherUserId, "2026-12-22 10:00:00", false);

    assertThatThrownBy(() -> notificationService.read(userId, othersNotification))
        .isInstanceOf(BusinessException.class)
        .extracting("errorCode")
        .isEqualTo(ErrorCode.FORBIDDEN);

    Map<String, Object> row = row(othersNotification);
    assertThat(row.get("status")).isEqualTo("UNREAD");
    assertThat(row.get("read_at")).isNull();
  }

  @Test
  @DisplayName("없는 알림을 읽음 처리하면 404 NOT_FOUND다")
  void rejectsMissingNotification() {
    assertThatThrownBy(() -> notificationService.read(userId, MISSING_NOTIFICATION_ID))
        .isInstanceOf(BusinessException.class)
        .extracting("errorCode")
        .isEqualTo(ErrorCode.NOT_FOUND);
  }

  @Test
  @DisplayName("모두 읽음은 안 읽은 내 알림만 READ로 바꾸고, 이미 읽은 알림의 read_at과 남의 알림은 그대로 둔다")
  void readsAllMineOnly() {
    Long unread1 = insertNotification(userId, "2026-12-22 10:00:00", false);
    Long unread2 = insertNotification(userId, "2026-12-22 10:00:10", false);
    Long alreadyRead = insertNotification(userId, "2026-12-22 10:00:20", true);
    Long others = insertNotification(otherUserId, "2026-12-22 10:00:30", false);

    notificationService.readAll(userId);

    assertThat(row(unread1).get("status")).isEqualTo("READ");
    assertThat(row(unread1).get("read_at")).isNotNull();
    assertThat(row(unread2).get("status")).isEqualTo("READ");
    assertThat(readAt(alreadyRead)).isEqualTo(ALREADY_READ_AT);
    assertThat(row(others).get("status")).isEqualTo("UNREAD");
    assertThat(row(others).get("read_at")).isNull();
    assertThat(notificationService.getMyNotifications(userId, null).unreadCount()).isZero();
    assertThat(notificationService.getMyNotifications(otherUserId, null).unreadCount())
        .isEqualTo(1);
  }

  @Test
  @DisplayName("안 읽은 알림이 없을 때 모두 읽음을 해도 오류가 나지 않는다")
  void readAllWithNothingUnread() {
    Long alreadyRead = insertNotification(userId, "2026-12-22 10:00:00", true);

    notificationService.readAll(userId);
    notificationService.readAll(userId);

    assertThat(readAt(alreadyRead)).isEqualTo(ALREADY_READ_AT);
  }

  private Map<String, Object> row(Long notificationId) {
    return jdbcTemplate.queryForMap("SELECT * FROM notification WHERE id = ?", notificationId);
  }

  private LocalDateTime readAt(Long notificationId) {
    return jdbcTemplate.queryForObject(
        "SELECT read_at FROM notification WHERE id = ?", LocalDateTime.class, notificationId);
  }

  private Long insertUser(String email) {
    jdbcTemplate.update(
        "INSERT INTO users (email, password_hash, name, terms_agreed_at, notify_opt_in) "
            + "VALUES (?, 'hash', '김민수', NOW(6), TRUE)",
        email);
    return jdbcTemplate.queryForObject("SELECT id FROM users WHERE email = ?", Long.class, email);
  }

  /** created_at을 정해서 넣어 정렬을 확인한다. read면 READ와 고정 read_at으로 넣는다. */
  private Long insertNotification(Long ownerId, String createdAt, boolean read) {
    jdbcTemplate.update(
        "INSERT INTO notification (user_id, type, title, body, status, read_at, created_at) "
            + "VALUES (?, 'HANDED_OVER', '다음 대기자에게 넘어갔어요', '테스트 시설 · 12/23 (수) 10:00', ?, ?, ?)",
        ownerId,
        read ? "READ" : "UNREAD",
        read ? ALREADY_READ_AT : null,
        createdAt);
    return jdbcTemplate.queryForObject("SELECT MAX(id) FROM notification", Long.class);
  }
}
