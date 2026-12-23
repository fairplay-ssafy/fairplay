package com.fairplay.notification;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fairplay.TestcontainersConfiguration;
import java.time.LocalDateTime;
import java.util.List;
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
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.IllegalTransactionStateException;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.MySQLContainer;

/** 트랜잭션 경계(커밋·롤백·MANDATORY)를 확인하므로 테스트 메서드에 @Transactional을 붙이지 않는다. */
@SpringBootTest
@Import(TestcontainersConfiguration.class)
class NotificationRecorderIntegrationTest {

  private static final String FACILITY_AND_TIME = "응봉공원 테니스장 · 12/4 (금) 21:00";
  private static final Long MISSING_RESERVATION_ID = 999_999_999L;

  @Autowired NotificationRecorder recorder;
  @Autowired TransactionTemplate transactionTemplate;
  @Autowired JdbcTemplate jdbcTemplate;
  @Autowired MySQLContainer<?> mysqlContainer;

  private Long userId;
  private Long slotId;

  @BeforeEach
  void setUp() {
    cleanUp();
    // 받는 사람을 잘못 고르면 드러나도록 다른 사용자를 먼저 만든다
    insertUser("other@example.com", true);
    userId = insertUser("owner@example.com", true);
    slotId = insertSlot();
  }

  /** 컨텍스트를 함께 쓰는 다른 테스트가 users를 지울 수 있게 남기지 않는다. */
  @AfterEach
  void cleanUp() {
    for (String table :
        List.of("notification", "reservation", "slot", "space", "facility", "users")) {
      jdbcTemplate.update("DELETE FROM " + table);
    }
  }

  @Test
  @DisplayName("OFFERED를 커밋하면 예약의 사용자에게 안 읽은 알림 1행이 남는다")
  void recordsOffered() {
    Long reservationId = insertReservation("HELD", 10);

    inTransaction(() -> recorder.recordOffered(reservationId));

    assertOnlyNotification(
        "OFFERED", reservationId, "자리가 잡혀 있어요", FACILITY_AND_TIME + " · 10분 안에 결제하세요");
  }

  @Test
  @DisplayName("OFFER_EXPIRED를 커밋하면 예약의 사용자에게 안 읽은 알림 1행이 남는다")
  void recordsOfferExpired() {
    Long reservationId = insertReservation("EXPIRED", 10);

    inTransaction(() -> recorder.recordOfferExpired(reservationId));

    assertOnlyNotification(
        "OFFER_EXPIRED", reservationId, "결제 기한이 지나 자리가 다음 순서로 넘어가요", FACILITY_AND_TIME);
  }

  @Test
  @DisplayName("HANDED_OVER를 커밋하면 취소된 예약의 사용자에게 안 읽은 알림 1행이 남는다")
  void recordsHandedOver() {
    Long reservationId = insertReservation("CANCELLED", 10);

    inTransaction(() -> recorder.recordHandedOver(reservationId));

    assertOnlyNotification("HANDED_OVER", reservationId, "다음 대기자에게 넘어갔어요", FACILITY_AND_TIME);
  }

  @Test
  @DisplayName("REFUNDED를 커밋하면 환불 금액이 담긴 안 읽은 알림 1행이 남는다")
  void recordsRefunded() {
    Long reservationId = insertReservation("EXPIRED", 10);

    inTransaction(() -> recorder.recordRefunded(reservationId, 6000));

    assertOnlyNotification(
        "REFUNDED", reservationId, "결제 기한이 지나 자동으로 환불했어요", FACILITY_AND_TIME + " · 6,000원");
  }

  @Test
  @DisplayName("결제 기한이 1분인 예약이면 본문도 1분으로 안내한다")
  void usesHoldMinutesOfReservation() {
    Long reservationId = insertReservation("HELD", 1);

    inTransaction(() -> recorder.recordOffered(reservationId));

    assertThat(jdbcTemplate.queryForObject("SELECT body FROM notification", String.class))
        .isEqualTo(FACILITY_AND_TIME + " · 1분 안에 결제하세요");
  }

  @ParameterizedTest
  @ValueSource(strings = {"UTC", "America/New_York"})
  @DisplayName("JVM 시간대가 서울이 아니어도 21시 슬롯의 날짜와 시각이 바뀌지 않는다")
  void readsStartAtRegardlessOfJvmTimeZone(String jvmTimeZone) {
    Long reservationId = insertReservation("HELD", 10);
    TimeZone original = TimeZone.getDefault();
    try {
      TimeZone.setDefault(TimeZone.getTimeZone(jvmTimeZone));
      // 드라이버가 시간대를 연결할 때 정하므로 application.yml과 같은 옵션으로 새로 연결한다
      NotificationTargetReader reader =
          new NotificationTargetReader(
              new JdbcTemplate(
                  new DriverManagerDataSource(
                      mysqlContainer.getJdbcUrl() + "?serverTimezone=Asia/Seoul",
                      mysqlContainer.getUsername(),
                      mysqlContainer.getPassword())));

      assertThat(reader.get(reservationId).startAt())
          .isEqualTo(LocalDateTime.of(2026, 12, 4, 21, 0));
    } finally {
      TimeZone.setDefault(original);
    }
  }

  @Test
  @DisplayName("알림 수신에 동의하지 않은 사용자여도 저장한다")
  void recordsEvenIfNotOptedIn() {
    jdbcTemplate.update("UPDATE users SET notify_opt_in = FALSE WHERE id = ?", userId);
    Long reservationId = insertReservation("HELD", 10);

    inTransaction(() -> recorder.recordOffered(reservationId));

    assertThat(countRows()).isEqualTo(1);
  }

  @Test
  @DisplayName("호출한 트랜잭션이 예외로 롤백되면 알림도 남지 않는다")
  void rollsBackWithCallerTransaction() {
    Long reservationId = insertReservation("HELD", 10);

    assertThatThrownBy(
            () ->
                inTransaction(
                    () -> {
                      recorder.recordOffered(reservationId);
                      // INSERT가 DB로 나갔는지 같은 커넥션으로 확인한 뒤 롤백시킨다
                      assertThat(countRows()).isEqualTo(1);
                      throw new IllegalStateException("상태 변경 실패");
                    }))
        .isInstanceOf(IllegalStateException.class)
        .hasMessage("상태 변경 실패");

    assertThat(countRows()).isZero();
  }

  @Test
  @DisplayName("트랜잭션 없이 호출하면 4종 모두 IllegalTransactionStateException이 나고 알림이 남지 않는다")
  void failsWithoutTransaction() {
    Long reservationId = insertReservation("HELD", 10);

    assertThatThrownBy(() -> recorder.recordOffered(reservationId))
        .isInstanceOf(IllegalTransactionStateException.class);
    assertThatThrownBy(() -> recorder.recordOfferExpired(reservationId))
        .isInstanceOf(IllegalTransactionStateException.class);
    assertThatThrownBy(() -> recorder.recordHandedOver(reservationId))
        .isInstanceOf(IllegalTransactionStateException.class);
    assertThatThrownBy(() -> recorder.recordRefunded(reservationId, 6000))
        .isInstanceOf(IllegalTransactionStateException.class);

    assertThat(countRows()).isZero();
  }

  @Test
  @DisplayName("없는 예약이면 IllegalArgumentException이 나고 앞서 한 변경까지 롤백된다")
  void rollsBackWhenReservationIsMissing() {
    Long reservationId = insertReservation("HELD", 10);

    assertThatThrownBy(
            () ->
                inTransaction(
                    () -> {
                      jdbcTemplate.update(
                          "UPDATE reservation SET status = 'EXPIRED' WHERE id = ?", reservationId);
                      recorder.recordOfferExpired(MISSING_RESERVATION_ID);
                    }))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining(MISSING_RESERVATION_ID.toString());

    assertThat(
            jdbcTemplate.queryForObject(
                "SELECT status FROM reservation WHERE id = ?", String.class, reservationId))
        .isEqualTo("HELD");
    assertThat(countRows()).isZero();
  }

  @Test
  @DisplayName("예약 id가 null이면 NullPointerException이 난다")
  void rejectsNullReservationId() {
    assertThatThrownBy(() -> inTransaction(() -> recorder.recordOffered(null)))
        .isInstanceOf(NullPointerException.class)
        .hasMessage("reservationId");
  }

  private void inTransaction(Runnable action) {
    transactionTemplate.executeWithoutResult(status -> action.run());
  }

  private void assertOnlyNotification(String type, Long reservationId, String title, String body) {
    Map<String, Object> row = jdbcTemplate.queryForMap("SELECT * FROM notification");
    assertThat(((Number) row.get("user_id")).longValue()).isEqualTo(userId);
    assertThat(row.get("type")).isEqualTo(type);
    assertThat(((Number) row.get("reservation_id")).longValue()).isEqualTo(reservationId);
    assertThat(row.get("title")).isEqualTo(title);
    assertThat(row.get("body")).isEqualTo(body);
    assertThat(row.get("read_at")).isNull();
    assertThat(row.get("status")).isEqualTo("UNREAD");
    assertThat(row.get("created_at")).isNotNull();
    assertThat(row.get("updated_at")).isEqualTo(row.get("created_at"));
  }

  private int countRows() {
    return jdbcTemplate.queryForObject("SELECT COUNT(*) FROM notification", Integer.class);
  }

  private Long insertUser(String email, boolean notifyOptIn) {
    jdbcTemplate.update(
        "INSERT INTO users (email, password_hash, name, terms_agreed_at, notify_opt_in) "
            + "VALUES (?, 'hash', '김민수', NOW(6), ?)",
        email,
        notifyOptIn);
    return jdbcTemplate.queryForObject("SELECT id FROM users WHERE email = ?", Long.class, email);
  }

  /** 2026-12-04(금) 21시 슬롯. UTC로 바꾸면 시각이, 9시간을 더하면 날짜까지 밀린다. */
  private Long insertSlot() {
    jdbcTemplate.update(
        "INSERT INTO facility (source_key, name, area_name, lat, lng, pay_type, source_updated_at) "
            + "VALUES ('notification-test', '응봉공원 테니스장', '성동구', 37.5, 127.0, 'PAID', '2026-12-01')");
    jdbcTemplate.update(
        "INSERT INTO space (facility_id, name, space_no, sport, weekday_svc_id) "
            + "SELECT id, '테니스장1', 1, '테니스장', 'NOTI-TEST' FROM facility");
    jdbcTemplate.update(
        "INSERT INTO slot (space_id, start_at, end_at, price, capacity, remaining) "
            + "SELECT id, '2026-12-04 21:00:00', '2026-12-04 23:00:00', 6000, 1, 0 FROM space");
    return jdbcTemplate.queryForObject("SELECT id FROM slot", Long.class);
  }

  /** 운영 코드처럼 created_at(기본값)과 expires_at을 같은 INSERT 문에서 정한다. */
  private Long insertReservation(String status, int holdMinutes) {
    jdbcTemplate.update(
        "INSERT INTO reservation (reservation_no, user_id, slot_id, type, status, expires_at) "
            + "VALUES ('FP-1204-0001', ?, ?, 'NORMAL', ?, NOW(6) + INTERVAL ? MINUTE)",
        userId,
        slotId,
        status,
        holdMinutes);
    return jdbcTemplate.queryForObject("SELECT id FROM reservation", Long.class);
  }
}
