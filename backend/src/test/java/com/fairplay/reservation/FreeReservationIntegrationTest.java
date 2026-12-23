package com.fairplay.reservation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fairplay.TestcontainersConfiguration;
import com.fairplay.global.error.BusinessException;
import com.fairplay.global.error.ErrorCode;
import com.fairplay.reservation.domain.ReservationStatus;
import com.fairplay.reservation.domain.ReservationType;
import com.fairplay.reservation.dto.CancelReservationResponse;
import com.fairplay.reservation.dto.HandOver;
import com.fairplay.reservation.dto.HoldResult;
import com.fairplay.reservation.dto.ReservationResponse;
import com.fairplay.reservation.dto.SlotFullData;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * 무료 일반 예약 즉시 확정과 무료 확정 취소 (docs/api-spec.md 5번, #177). 커밋 결과를 확인하므로 테스트 메서드에 @Transactional을 붙이지
 * 않는다.
 *
 * <p>테스트 설정은 스케줄링과 Kafka 리스너를 끄므로 outbox 행은 PENDING으로 남고, 만료 Scheduler는 직접 부른다.
 */
@SpringBootTest
@Import(TestcontainersConfiguration.class)
@ExtendWith(OutputCaptureExtension.class)
class FreeReservationIntegrationTest {

  private static final String NO_PAYMENT_WARNING = "confirmed reservation has no approved payment";

  @Autowired ReservationService reservationService;
  @Autowired ReservationExpiryScheduler reservationExpiryScheduler;
  @Autowired JdbcTemplate jdbcTemplate;

  private Long userId;
  private Long otherUserId;
  private Long spaceId;
  private int sequence;

  @BeforeEach
  void setUp() {
    deleteAll();
    userId = insertUser();
    otherUserId = insertUser();
    jdbcTemplate.update(
        "INSERT INTO facility (source_key, name, area_name, lat, lng, pay_type, source_updated_at) "
            + "VALUES ('free-test', '무료 시설', '중구', 37.5, 127.0, 'FREE', '2026-12-01')");
    jdbcTemplate.update(
        "INSERT INTO space (facility_id, name, space_no, sport, weekday_svc_id) "
            + "SELECT id, '운동장1', 1, '운동장', 'FREE-TEST' FROM facility");
    spaceId = jdbcTemplate.queryForObject("SELECT id FROM space", Long.class);
  }

  /** 정합성 검사 뒤에, 컨텍스트를 함께 쓰는 다른 테스트가 slot·users를 지울 수 있게 행을 남기지 않는다. */
  @AfterEach
  void tearDown() {
    try {
      assertConsistencyQueriesReturnNoRows();
    } finally {
      deleteAll();
    }
  }

  @Test
  @DisplayName("무료 슬롯이면 자리를 1 줄이고 기한 없는 CONFIRMED 예약과 이력 1행만 남기며 결제·이벤트는 만들지 않는다")
  void confirmsFreeReservationImmediately() {
    Long slotId = insertSlot(tomorrowAt(10), 0, 2);
    LocalDateTime dbNowBefore = dbTime("SELECT NOW(6)");

    HoldResult result = reservationService.hold(userId, slotId);

    LocalDateTime dbNowAfter = dbTime("SELECT NOW(6)");
    assertThat(result.created()).isTrue();
    ReservationResponse reservation = result.reservation();
    assertThat(reservation.reservationNo()).matches("FP-\\d{4}-\\d{4}");
    assertThat(reservation.type()).isEqualTo(ReservationType.NORMAL);
    assertThat(reservation.status()).isEqualTo(ReservationStatus.CONFIRMED);
    assertThat(reservation.expiresAt()).isNull();
    assertThat(reservation.amount()).isZero();
    assertThat(remaining(slotId)).isEqualTo(1);

    Map<String, Object> row = jdbcTemplate.queryForMap("SELECT * FROM reservation");
    assertThat(((Number) row.get("id")).longValue()).isEqualTo(reservation.reservationId());
    assertThat(((Number) row.get("user_id")).longValue()).isEqualTo(userId);
    assertThat(((Number) row.get("slot_id")).longValue()).isEqualTo(slotId);
    assertThat(row.get("type")).isEqualTo("NORMAL");
    assertThat(row.get("status")).isEqualTo("CONFIRMED");
    assertThat(row.get("expires_at")).isNull();
    assertThat(row.get("waitlist_id")).isNull();
    assertThat(((Number) row.get("active_flag")).intValue()).isEqualTo(1);
    assertThat(dbTime("SELECT confirmed_at FROM reservation")).isBetween(dbNowBefore, dbNowAfter);

    Map<String, Object> history = jdbcTemplate.queryForMap("SELECT * FROM status_history");
    assertThat(history.get("target_type")).isEqualTo("RESERVATION");
    assertThat(((Number) history.get("target_id")).longValue())
        .isEqualTo(reservation.reservationId());
    assertThat(history.get("from_status")).isNull();
    assertThat(history.get("to_status")).isEqualTo("CONFIRMED");
    assertThat(history.get("reason")).isNull();

    assertThat(count("payment")).isZero();
    assertThat(count("outbox")).isZero();
    assertThat(count("notification")).isZero();
  }

  @Test
  @DisplayName("무료 슬롯을 다시 요청하면 기존 확정 예약을 돌려주고 자리·이력은 그대로다")
  void returnsExistingFreeReservation() {
    Long slotId = insertSlot(tomorrowAt(10), 0, 2);
    HoldResult first = reservationService.hold(userId, slotId);

    HoldResult second = reservationService.hold(userId, slotId);

    assertThat(second.created()).isFalse();
    assertThat(second.reservation()).isEqualTo(first.reservation());
    assertThat(second.reservation().status()).isEqualTo(ReservationStatus.CONFIRMED);
    assertThat(second.reservation().expiresAt()).isNull();
    assertThat(remaining(slotId)).isEqualTo(1);
    assertThat(count("reservation")).isEqualTo(1);
    assertThat(count("status_history")).isEqualTo(1);
  }

  @Test
  @DisplayName("무료 슬롯이 마감이면 SLOT_FULL과 WAITING 대기 인원을 주고 아무것도 남기지 않는다")
  void reportsSlotFullForFreeSlot() {
    Long slotId = insertSlot(tomorrowAt(10), 0, 1);
    reservationService.hold(otherUserId, slotId);
    insertWaitlist(insertUser(), slotId, "WAITING");

    assertThatThrownBy(() -> reservationService.hold(userId, slotId))
        .isInstanceOfSatisfying(
            BusinessException.class,
            error -> {
              assertThat(error.getErrorCode()).isEqualTo(ErrorCode.SLOT_FULL);
              assertThat(error.getData()).isEqualTo(new SlotFullData(1));
            });

    assertThat(remaining(slotId)).isZero();
    assertThat(count("reservation")).isEqualTo(1);
    assertThat(count("status_history")).isEqualTo(1);
  }

  @Test
  @DisplayName("같은 날 무료 확정 예약이 있으면 다른 무료·유료 슬롯은 DAILY_LIMIT_EXCEEDED이고 다른 날은 잡을 수 있다")
  void limitsFreeReservationPerDate() {
    reservationService.hold(userId, insertSlot(tomorrowAt(10), 0, 1));
    Long sameDateFreeSlotId = insertSlot(tomorrowAt(14), 0, 1);
    Long sameDatePaidSlotId = insertSlot(tomorrowAt(18), 6000, 1);
    Long otherDateFreeSlotId = insertSlot(tomorrowAt(10) + " + INTERVAL 1 DAY", 0, 1);

    assertBusinessError(
        () -> reservationService.hold(userId, sameDateFreeSlotId), ErrorCode.DAILY_LIMIT_EXCEEDED);
    assertBusinessError(
        () -> reservationService.hold(userId, sameDatePaidSlotId), ErrorCode.DAILY_LIMIT_EXCEEDED);

    assertThat(remaining(sameDateFreeSlotId)).isEqualTo(1);
    assertThat(remaining(sameDatePaidSlotId)).isEqualTo(1);
    assertThat(reservationService.hold(userId, otherDateFreeSlotId).created()).isTrue();
  }

  @Test
  @DisplayName("같은 날 유료 임시 예약이 있으면 무료 슬롯도 DAILY_LIMIT_EXCEEDED다")
  void limitsFreeReservationWhenPaidHoldExists() {
    reservationService.hold(userId, insertSlot(tomorrowAt(10), 6000, 1));
    Long freeSlotId = insertSlot(tomorrowAt(14), 0, 1);

    assertBusinessError(
        () -> reservationService.hold(userId, freeSlotId), ErrorCode.DAILY_LIMIT_EXCEEDED);

    assertThat(remaining(freeSlotId)).isEqualTo(1);
    assertThat(count("reservation")).isEqualTo(1);
  }

  @Test
  @DisplayName("무료 확정 예약을 취소하면 환불액 0, 결제 기록 없이 승계 대기 자리 +1·outbox 1건이고 경고 로그를 남기지 않는다")
  void cancelsFreeReservationWithoutWarning(CapturedOutput output) {
    Long slotId = insertSlot(tomorrowAt(10), 0, 1);
    Long reservationId = reservationService.hold(userId, slotId).reservation().reservationId();
    insertWaitlist(otherUserId, slotId, "WAITING");

    CancelReservationResponse response = reservationService.cancel(userId, reservationId);

    assertThat(response.reservationId()).isEqualTo(reservationId);
    assertThat(response.status()).isEqualTo(ReservationStatus.CANCELLED);
    assertThat(response.handOver()).isEqualTo(HandOver.WAITLIST);
    assertThat(response.refundAmount()).isZero();

    Map<String, Object> reservation =
        jdbcTemplate.queryForMap("SELECT * FROM reservation WHERE id = ?", reservationId);
    assertThat(reservation.get("status")).isEqualTo("CANCELLED");
    assertThat(reservation.get("close_reason")).isEqualTo("USER_CANCEL");
    assertThat(reservation.get("expires_at")).isNull();
    assertThat(slotCounters(slotId)).containsExactly(0, 1);
    assertThat(count("payment")).isZero();
    assertThat(
            jdbcTemplate.queryForObject(
                "SELECT event_type FROM outbox WHERE slot_id = ?", String.class, slotId))
        .isEqualTo("ReservationCancelled");
    assertThat(
            jdbcTemplate.queryForList(
                "SELECT CONCAT(target_type, ':', COALESCE(from_status, '-'), '>', to_status) "
                    + "FROM status_history ORDER BY id",
                String.class))
        .containsExactly("RESERVATION:->CONFIRMED", "RESERVATION:CONFIRMED>CANCELLED");
    assertThat(output.getAll()).doesNotContain(NO_PAYMENT_WARNING);
  }

  @Test
  @DisplayName("유료 확정 예약에 승인 결제가 없으면 취소는 진행하고 경고 로그를 남긴다")
  void warnsWhenPaidReservationHasNoApprovedPayment(CapturedOutput output) {
    Long slotId = insertSlot(tomorrowAt(10), 6000, 1);
    jdbcTemplate.update("UPDATE slot SET remaining = 0 WHERE id = ?", slotId);
    jdbcTemplate.update(
        "INSERT INTO reservation (reservation_no, user_id, slot_id, type, expires_at, status, confirmed_at) "
            + "VALUES ('FP-TEST-0001', ?, ?, 'NORMAL', NOW(6) + INTERVAL 10 MINUTE, 'CONFIRMED', NOW(6))",
        userId,
        slotId);
    Long reservationId = jdbcTemplate.queryForObject("SELECT MAX(id) FROM reservation", Long.class);

    CancelReservationResponse response = reservationService.cancel(userId, reservationId);

    assertThat(response.refundAmount()).isZero();
    assertThat(output.getAll()).contains(NO_PAYMENT_WARNING);
  }

  @Test
  @DisplayName("만료 Scheduler는 기한이 NULL인 무료 확정 예약을 건드리지 않는다")
  void expirySchedulerIgnoresFreeConfirmedReservation() {
    Long slotId = insertSlot(tomorrowAt(10), 0, 1);
    Long reservationId = reservationService.hold(userId, slotId).reservation().reservationId();

    reservationExpiryScheduler.expireDue();

    Map<String, Object> reservation =
        jdbcTemplate.queryForMap("SELECT * FROM reservation WHERE id = ?", reservationId);
    assertThat(reservation.get("status")).isEqualTo("CONFIRMED");
    assertThat(reservation.get("closed_at")).isNull();
    assertThat(reservation.get("close_reason")).isNull();
    assertThat(remaining(slotId)).isZero();
    assertThat(count("status_history")).isEqualTo(1);
    assertThat(count("outbox")).isZero();
  }

  private static void assertBusinessError(ThrowingCallable call, ErrorCode expected) {
    assertThatThrownBy(call)
        .isInstanceOfSatisfying(
            BusinessException.class, error -> assertThat(error.getErrorCode()).isEqualTo(expected));
  }

  /** docs/erd.md 정합성 검사 쿼리 ①·②·③·⑤는 항상 0행이어야 한다. */
  private void assertConsistencyQueriesReturnNoRows() {
    assertThat(
            jdbcTemplate.queryForList(
                """
                SELECT s.id, s.capacity, s.remaining, s.pending_assignment, COUNT(r.id) AS active FROM slot s
                LEFT JOIN reservation r ON r.slot_id = s.id AND r.status IN ('HELD','CONFIRMED')
                GROUP BY s.id HAVING s.capacity <> s.remaining + s.pending_assignment + COUNT(r.id)
                """))
        .as("① 슬롯 자리 수")
        .isEmpty();
    assertThat(
            jdbcTemplate.queryForList(
                """
                SELECT r.user_id, s.slot_date FROM reservation r JOIN slot s ON s.id = r.slot_id
                WHERE r.status IN ('HELD','CONFIRMED') GROUP BY r.user_id, s.slot_date HAVING COUNT(*) > 1
                """))
        .as("② 1인 한도")
        .isEmpty();
    assertThat(
            jdbcTemplate.queryForList(
                """
                SELECT w.slot_id FROM waitlist w WHERE w.status = 'OFFERED' GROUP BY w.slot_id
                HAVING COUNT(*) <> (SELECT COUNT(*) FROM reservation r WHERE r.slot_id = w.slot_id AND r.type = 'SUCCESSION' AND r.status = 'HELD')
                """))
        .as("③ 중복 승계")
        .isEmpty();
    assertThat(
            jdbcTemplate.queryForList(
                "SELECT id FROM reservation WHERE status = 'HELD' AND expires_at < NOW(6) - INTERVAL 1 MINUTE"))
        .as("⑤ 만료 처리 멈춤")
        .isEmpty();
  }

  private void deleteAll() {
    for (String table :
        List.of(
            "notification",
            "status_history",
            "outbox",
            "payment",
            "reservation",
            "waitlist",
            "slot",
            "space",
            "facility",
            "users")) {
      jdbcTemplate.update("DELETE FROM " + table);
    }
  }

  /** 내일 그 시각을 뜻하는 SQL 식. */
  private static String tomorrowAt(int hour) {
    return "TIMESTAMP(CURDATE()) + INTERVAL 1 DAY + INTERVAL " + hour + " HOUR";
  }

  private Long insertUser() {
    String email = "free-" + ++sequence + "@example.com";
    jdbcTemplate.update(
        "INSERT INTO users (email, password_hash, name, terms_agreed_at) "
            + "VALUES (?, 'hash', '김민수', NOW(6))",
        email);
    return jdbcTemplate.queryForObject("SELECT id FROM users WHERE email = ?", Long.class, email);
  }

  /** startAt은 DB 시각 기준 SQL 식이다. */
  private Long insertSlot(String startAt, int price, int capacity) {
    jdbcTemplate.update(
        "INSERT INTO slot (space_id, start_at, end_at, price, capacity, remaining) "
            + "VALUES (?, %1$s, %1$s + INTERVAL 2 HOUR, ?, ?, ?)".formatted(startAt),
        spaceId,
        price,
        capacity,
        capacity);
    return jdbcTemplate.queryForObject("SELECT MAX(id) FROM slot", Long.class);
  }

  private void insertWaitlist(Long waitingUserId, Long slotId, String status) {
    jdbcTemplate.update(
        "INSERT INTO waitlist (user_id, slot_id, status) VALUES (?, ?, ?)",
        waitingUserId,
        slotId,
        status);
  }

  private int remaining(Long slotId) {
    return jdbcTemplate.queryForObject(
        "SELECT remaining FROM slot WHERE id = ?", Integer.class, slotId);
  }

  /** [remaining, pending_assignment] */
  private List<Integer> slotCounters(Long slotId) {
    return jdbcTemplate.queryForObject(
        "SELECT remaining, pending_assignment FROM slot WHERE id = ?",
        (rs, rowNum) -> List.of(rs.getInt(1), rs.getInt(2)),
        slotId);
  }

  private int count(String table) {
    return jdbcTemplate.queryForObject("SELECT COUNT(*) FROM " + table, Integer.class);
  }

  /** 드라이버의 시간대 변환을 거치지 않도록 문자열로 읽는다. */
  private LocalDateTime dbTime(String sql) {
    String value = jdbcTemplate.queryForObject("SELECT CAST((" + sql + ") AS CHAR)", String.class);
    return LocalDateTime.parse(value.replace(' ', 'T'));
  }
}
