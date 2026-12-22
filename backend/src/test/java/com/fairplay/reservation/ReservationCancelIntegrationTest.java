package com.fairplay.reservation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fairplay.TestcontainersConfiguration;
import com.fairplay.global.error.BusinessException;
import com.fairplay.global.error.ErrorCode;
import com.fairplay.reservation.domain.ReservationStatus;
import com.fairplay.reservation.dto.CancelReservationResponse;
import com.fairplay.reservation.dto.HandOver;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.List;
import java.util.Map;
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

/**
 * 확정 예약 취소 (docs/api-spec.md 5번). 커밋과 롤백 결과를 확인하므로 테스트 메서드에 @Transactional을 붙이지 않는다.
 *
 * <p>테스트 설정은 스케줄링과 Kafka 리스너를 끄므로 outbox 행은 PENDING으로 남는다.
 */
@SpringBootTest
@Import(TestcontainersConfiguration.class)
class ReservationCancelIntegrationTest {

  private static final String ONE_DAY_LATER =
      "TIMESTAMP(CURDATE()) + INTERVAL 1 DAY + INTERVAL 10 HOUR";

  @Autowired ReservationService reservationService;
  @Autowired JdbcTemplate jdbcTemplate;
  @Autowired ObjectMapper objectMapper;

  private Long userId;
  private Long spaceId;
  private int sequence;

  @BeforeEach
  void setUp() {
    deleteAll();
    userId = insertUser();
    jdbcTemplate.update(
        "INSERT INTO facility (source_key, name, area_name, lat, lng, pay_type, source_updated_at) "
            + "VALUES ('cancel-test', '테스트 시설', '중구', 37.5, 127.0, 'PAID', '2026-12-01')");
    jdbcTemplate.update(
        "INSERT INTO space (facility_id, name, space_no, sport, weekday_svc_id) "
            + "SELECT id, '테니스장1', 1, '테니스장', 'CANCEL-TEST' FROM facility");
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
  @DisplayName("확정 예약을 취소하면 예약 CANCELLED, 결제 REFUNDED, 승계 대기 자리 +1, outbox 1건, 이력 2행을 남긴다")
  void cancelsConfirmedReservation() throws Exception {
    Long slotId = insertSlot(ONE_DAY_LATER, 1, 0, 0);
    Long reservationId = insertReservation(userId, slotId, "CONFIRMED");
    Long paymentId = insertPayment(reservationId, "APPROVED", 6000);

    CancelReservationResponse response = reservationService.cancel(userId, reservationId);

    assertThat(response.reservationId()).isEqualTo(reservationId);
    assertThat(response.status()).isEqualTo(ReservationStatus.CANCELLED);
    assertThat(response.handOver()).isEqualTo(HandOver.OPEN);
    assertThat(response.refundAmount()).isEqualTo(6000);

    Map<String, Object> reservation = row("reservation", reservationId);
    assertThat(reservation.get("status")).isEqualTo("CANCELLED");
    assertThat(reservation.get("close_reason")).isEqualTo("USER_CANCEL");
    assertThat(reservation.get("closed_at")).isNotNull();
    assertThat(reservation.get("active_flag")).isNull();

    Map<String, Object> payment = row("payment", paymentId);
    assertThat(payment.get("status")).isEqualTo("REFUNDED");
    assertThat(payment.get("refund_reason")).isEqualTo("RESERVATION_CANCELLED");
    assertThat(payment.get("refunded_at")).isNotNull();

    // remaining은 그대로, 승계 처리 대기 자리만 늘어난다
    assertThat(slotCounters(slotId)).containsExactly(0, 1);

    Map<String, Object> outbox = jdbcTemplate.queryForMap("SELECT * FROM outbox");
    assertThat(outbox.get("event_type")).isEqualTo("ReservationCancelled");
    assertThat(((Number) outbox.get("slot_id")).longValue()).isEqualTo(slotId);
    assertThat(outbox.get("status")).isEqualTo("PENDING");
    JsonNode payload = objectMapper.readTree(outbox.get("payload").toString());
    assertThat(payload.size()).isEqualTo(1);
    assertThat(payload.get("reservationId").asLong()).isEqualTo(reservationId);

    List<Map<String, Object>> histories =
        jdbcTemplate.queryForList("SELECT * FROM status_history ORDER BY id");
    assertThat(histories).hasSize(2);
    Map<String, Object> reservationHistory = histories.get(0);
    assertThat(reservationHistory.get("target_type")).isEqualTo("RESERVATION");
    assertThat(((Number) reservationHistory.get("target_id")).longValue()).isEqualTo(reservationId);
    assertThat(reservationHistory.get("from_status")).isEqualTo("CONFIRMED");
    assertThat(reservationHistory.get("to_status")).isEqualTo("CANCELLED");
    assertThat(reservationHistory.get("reason")).isNull();
    assertThat(reservationHistory.get("event_id")).isEqualTo(outbox.get("event_id"));
    Map<String, Object> paymentHistory = histories.get(1);
    assertThat(paymentHistory.get("target_type")).isEqualTo("PAYMENT");
    assertThat(((Number) paymentHistory.get("target_id")).longValue()).isEqualTo(paymentId);
    assertThat(paymentHistory.get("from_status")).isEqualTo("APPROVED");
    assertThat(paymentHistory.get("to_status")).isEqualTo("REFUNDED");
    assertThat(paymentHistory.get("reason")).isEqualTo("RESERVATION_CANCELLED");
    assertThat(paymentHistory.get("event_id")).isNull();

    // 취소자에게 가는 HANDED_OVER 알림은 실제 배정(#70) 때 만든다
    assertThat(count("notification")).isZero();
  }

  @Test
  @DisplayName("같은 슬롯에 WAITING 대기가 있으면 handOver는 WAITLIST이고 대기는 그대로다")
  void handsOverToWaitlistWhenWaiting() {
    Long slotId = insertSlot(ONE_DAY_LATER, 1, 0, 0);
    Long reservationId = insertReservation(userId, slotId, "CONFIRMED");
    insertPayment(reservationId, "APPROVED", 6000);
    Long waitlistId = insertWaitlist(insertUser(), slotId, "WAITING");

    CancelReservationResponse response = reservationService.cancel(userId, reservationId);

    assertThat(response.handOver()).isEqualTo(HandOver.WAITLIST);
    assertThat(row("waitlist", waitlistId).get("status")).isEqualTo("WAITING");
    assertThat(slotCounters(slotId)).containsExactly(0, 1);
    assertThat(count("notification")).isZero();
  }

  @Test
  @DisplayName("같은 슬롯에 WAITING 없이 끝난 대기만 있거나 다른 슬롯에만 WAITING이 있으면 handOver는 OPEN이다")
  void opensWhenNoWaitingOnSameSlot() {
    Long slotId = insertSlot(ONE_DAY_LATER, 1, 0, 0);
    Long reservationId = insertReservation(userId, slotId, "CONFIRMED");
    insertPayment(reservationId, "APPROVED", 6000);
    for (String closed : List.of("ASSIGNED", "OFFER_EXPIRED", "SKIPPED_LIMIT", "CANCELLED")) {
      insertWaitlist(insertUser(), slotId, closed);
    }
    Long otherSlotId =
        insertSlot("TIMESTAMP(CURDATE()) + INTERVAL 2 DAY + INTERVAL 10 HOUR", 1, 0, 0);
    insertReservation(insertUser(), otherSlotId, "CONFIRMED");
    insertWaitlist(insertUser(), otherSlotId, "WAITING");

    CancelReservationResponse response = reservationService.cancel(userId, reservationId);

    assertThat(response.handOver()).isEqualTo(HandOver.OPEN);
  }

  @Test
  @DisplayName("승계 예약을 취소해도 같은 흐름이고 원래 대기(ASSIGNED)는 그대로다")
  void cancelsSuccessionReservation() {
    Long slotId = insertSlot(ONE_DAY_LATER, 1, 0, 0);
    Long waitlistId = insertWaitlist(userId, slotId, "ASSIGNED");
    Long reservationId = insertSuccession(userId, slotId, waitlistId, "CONFIRMED");
    Long paymentId = insertPayment(reservationId, "APPROVED", 6000);

    CancelReservationResponse response = reservationService.cancel(userId, reservationId);

    assertThat(response.status()).isEqualTo(ReservationStatus.CANCELLED);
    assertThat(response.refundAmount()).isEqualTo(6000);
    assertThat(row("reservation", reservationId).get("status")).isEqualTo("CANCELLED");
    assertThat(row("payment", paymentId).get("status")).isEqualTo("REFUNDED");
    assertThat(row("waitlist", waitlistId).get("status")).isEqualTo("ASSIGNED");
    assertThat(slotCounters(slotId)).containsExactly(0, 1);
    assertThat(count("outbox")).isEqualTo(1);
    assertThat(count("notification")).isZero();
  }

  @Test
  @DisplayName("CONFIRMED인데 승인 결제가 없으면 취소는 진행하고 환불액 0, 결제 이력 없이 예약 이력 1행만 남긴다")
  void cancelsWithoutApprovedPayment() {
    Long slotId = insertSlot(ONE_DAY_LATER, 1, 0, 0);
    Long reservationId = insertReservation(userId, slotId, "CONFIRMED");
    Long failedPaymentId = insertPayment(reservationId, "FAILED", 6000);

    CancelReservationResponse response = reservationService.cancel(userId, reservationId);

    assertThat(response.refundAmount()).isZero();
    assertThat(row("reservation", reservationId).get("status")).isEqualTo("CANCELLED");
    Map<String, Object> failed = row("payment", failedPaymentId);
    assertThat(failed.get("status")).isEqualTo("FAILED");
    assertThat(failed.get("refunded_at")).isNull();
    assertThat(failed.get("refund_reason")).isNull();
    assertThat(slotCounters(slotId)).containsExactly(0, 1);
    assertThat(count("outbox")).isEqualTo(1);
    assertThat(jdbcTemplate.queryForList("SELECT target_type FROM status_history", String.class))
        .containsExactly("RESERVATION");
  }

  @Test
  @DisplayName("이용 시작 61분 전이면 취소할 수 있다")
  void cancelsJustBeforeDeadline() {
    Long slotId = insertSlot("NOW(6) + INTERVAL 61 MINUTE", 1, 0, 0);
    Long reservationId = insertReservation(userId, slotId, "CONFIRMED");
    insertPayment(reservationId, "APPROVED", 6000);

    CancelReservationResponse response = reservationService.cancel(userId, reservationId);

    assertThat(response.status()).isEqualTo(ReservationStatus.CANCELLED);
    assertThat(slotCounters(slotId)).containsExactly(0, 1);
  }

  @Test
  @DisplayName("이용 시작 59분 전이면 CANCEL_DEADLINE_PASSED이고 아무것도 바꾸지 않는다")
  void rejectsAfterDeadline() {
    Long slotId = insertSlot("NOW(6) + INTERVAL 59 MINUTE", 1, 0, 0);
    Long reservationId = insertReservation(userId, slotId, "CONFIRMED");
    insertPayment(reservationId, "APPROVED", 6000);

    assertCancelRejected(userId, reservationId, ErrorCode.CANCEL_DEADLINE_PASSED);
  }

  @Test
  @DisplayName("이미 시작한 슬롯의 확정 예약이면 CANCEL_DEADLINE_PASSED다")
  void rejectsAfterStart() {
    Long slotId = insertSlot("NOW(6) - INTERVAL 10 MINUTE", 1, 0, 0);
    Long reservationId = insertReservation(userId, slotId, "CONFIRMED");
    insertPayment(reservationId, "APPROVED", 6000);

    assertCancelRejected(userId, reservationId, ErrorCode.CANCEL_DEADLINE_PASSED);
  }

  @Test
  @DisplayName("HELD 예약이면 INVALID_STATE이고 아무것도 바꾸지 않는다")
  void rejectsHeld() {
    Long slotId = insertSlot(ONE_DAY_LATER, 1, 0, 0);
    Long reservationId = insertReservation(userId, slotId, "HELD");

    assertCancelRejected(userId, reservationId, ErrorCode.INVALID_STATE);
  }

  @ParameterizedTest
  @ValueSource(strings = {"CANCELLED", "EXPIRED"})
  @DisplayName("끝난 예약이면 INVALID_STATE이고 아무것도 바꾸지 않는다")
  void rejectsClosed(String status) {
    // 끝난 예약은 자리를 차지하지 않으므로 자리를 되돌려 둔다
    Long slotId = insertSlot(ONE_DAY_LATER, 1, 1, 0);
    Long reservationId = insertReservation(userId, slotId, status);
    insertPayment(reservationId, "REFUNDED", 6000);

    assertCancelRejected(userId, reservationId, ErrorCode.INVALID_STATE);
  }

  @Test
  @DisplayName("끝난 예약이면 마감이 지났어도 INVALID_STATE다")
  void prefersInvalidStateOverDeadline() {
    Long slotId = insertSlot("NOW(6) + INTERVAL 30 MINUTE", 1, 1, 0);
    Long reservationId = insertReservation(userId, slotId, "CANCELLED");

    assertCancelRejected(userId, reservationId, ErrorCode.INVALID_STATE);
  }

  @Test
  @DisplayName("남의 확정 예약이면 FORBIDDEN이고 아무것도 바꾸지 않는다")
  void rejectsOthersConfirmed() {
    Long slotId = insertSlot(ONE_DAY_LATER, 1, 0, 0);
    Long reservationId = insertReservation(insertUser(), slotId, "CONFIRMED");
    insertPayment(reservationId, "APPROVED", 6000);

    assertCancelRejected(userId, reservationId, ErrorCode.FORBIDDEN);
  }

  @Test
  @DisplayName("남의 예약이면 끝난 예약이어도 상태와 상관없이 FORBIDDEN이다")
  void rejectsOthersClosed() {
    Long slotId = insertSlot(ONE_DAY_LATER, 1, 1, 0);
    Long reservationId = insertReservation(insertUser(), slotId, "CANCELLED");

    assertCancelRejected(userId, reservationId, ErrorCode.FORBIDDEN);
  }

  @Test
  @DisplayName("없는 예약이면 NOT_FOUND다")
  void rejectsMissing() {
    Long slotId = insertSlot(ONE_DAY_LATER, 1, 0, 0);
    Long reservationId = insertReservation(userId, slotId, "CONFIRMED");

    assertCancelRejected(userId, reservationId + 1000, ErrorCode.NOT_FOUND);
  }

  @Test
  @DisplayName("같은 예약을 두 번 취소하면 두 번째는 INVALID_STATE이고 자리·outbox·이력이 더 늘지 않는다")
  void rejectsSecondCancel() {
    Long slotId = insertSlot(ONE_DAY_LATER, 1, 0, 0);
    Long reservationId = insertReservation(userId, slotId, "CONFIRMED");
    insertPayment(reservationId, "APPROVED", 6000);
    reservationService.cancel(userId, reservationId);

    assertCancelRejected(userId, reservationId, ErrorCode.INVALID_STATE);

    assertThat(slotCounters(slotId)).containsExactly(0, 1);
    assertThat(count("outbox")).isEqualTo(1);
    assertThat(count("status_history")).isEqualTo(2);
  }

  /** 거절되면 예약·결제·슬롯·대기·outbox·이력·알림이 그대로여야 한다. */
  private void assertCancelRejected(Long requesterId, Long reservationId, ErrorCode expected) {
    List<String> tables =
        List.of("reservation", "payment", "slot", "waitlist", "outbox", "status_history");
    List<List<Map<String, Object>>> before = tables.stream().map(this::rows).toList();
    int notificationsBefore = count("notification");

    assertThatThrownBy(() -> reservationService.cancel(requesterId, reservationId))
        .isInstanceOfSatisfying(
            BusinessException.class, error -> assertThat(error.getErrorCode()).isEqualTo(expected));

    assertThat(tables.stream().map(this::rows).toList()).isEqualTo(before);
    assertThat(count("notification")).isEqualTo(notificationsBefore);
  }

  /** docs/erd.md 정합성 검사 쿼리 ①·②·③. */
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

  private Long insertUser() {
    String email = "cancel-" + ++sequence + "@example.com";
    jdbcTemplate.update(
        "INSERT INTO users (email, password_hash, name, terms_agreed_at) "
            + "VALUES (?, 'hash', '김민수', NOW(6))",
        email);
    return jdbcTemplate.queryForObject("SELECT id FROM users WHERE email = ?", Long.class, email);
  }

  /** startAt은 DB 시각 기준 SQL 식이다. */
  private Long insertSlot(String startAt, int capacity, int remaining, int pendingAssignment) {
    jdbcTemplate.update(
        "INSERT INTO slot (space_id, start_at, end_at, price, capacity, remaining, pending_assignment) "
            + "VALUES (?, %1$s, %1$s + INTERVAL 2 HOUR, 6000, ?, ?, ?)".formatted(startAt),
        spaceId,
        capacity,
        remaining,
        pendingAssignment);
    return lastId("slot");
  }

  private Long insertReservation(Long ownerId, Long slotId, String status) {
    jdbcTemplate.update(
        "INSERT INTO reservation (reservation_no, user_id, slot_id, type, expires_at, status) "
            + "VALUES (?, ?, ?, 'NORMAL', NOW(6) + INTERVAL 10 MINUTE, ?)",
        "FP-TEST-%04d".formatted(++sequence),
        ownerId,
        slotId,
        status);
    return lastId("reservation");
  }

  private Long insertSuccession(Long ownerId, Long slotId, Long waitlistId, String status) {
    jdbcTemplate.update(
        "INSERT INTO reservation "
            + "(reservation_no, user_id, slot_id, type, waitlist_id, expires_at, status) "
            + "VALUES (?, ?, ?, 'SUCCESSION', ?, NOW(6) + INTERVAL 10 MINUTE, ?)",
        "FP-TEST-%04d".formatted(++sequence),
        ownerId,
        slotId,
        waitlistId,
        status);
    return lastId("reservation");
  }

  private Long insertWaitlist(Long waitingUserId, Long slotId, String status) {
    jdbcTemplate.update(
        "INSERT INTO waitlist (user_id, slot_id, status) VALUES (?, ?, ?)",
        waitingUserId,
        slotId,
        status);
    return lastId("waitlist");
  }

  private Long insertPayment(Long reservationId, String status, int amount) {
    jdbcTemplate.update(
        "INSERT INTO payment (reservation_id, idempotency_key, scenario, amount, status) "
            + "VALUES (?, ?, 'APPROVE', ?, ?)",
        reservationId,
        "cancel-test-" + ++sequence,
        amount,
        status);
    return lastId("payment");
  }

  private Map<String, Object> row(String table, Long id) {
    return jdbcTemplate.queryForMap("SELECT * FROM " + table + " WHERE id = ?", id);
  }

  private List<Map<String, Object>> rows(String table) {
    return jdbcTemplate.queryForList("SELECT * FROM " + table + " ORDER BY id");
  }

  /** [remaining, pending_assignment] */
  private List<Integer> slotCounters(Long slotId) {
    return jdbcTemplate.queryForObject(
        "SELECT remaining, pending_assignment FROM slot WHERE id = ?",
        (rs, rowNum) -> List.of(rs.getInt(1), rs.getInt(2)),
        slotId);
  }

  private Long lastId(String table) {
    return jdbcTemplate.queryForObject("SELECT MAX(id) FROM " + table, Long.class);
  }

  private int count(String table) {
    return jdbcTemplate.queryForObject("SELECT COUNT(*) FROM " + table, Integer.class);
  }
}
