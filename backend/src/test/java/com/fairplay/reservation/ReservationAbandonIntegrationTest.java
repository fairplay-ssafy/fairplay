package com.fairplay.reservation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fairplay.TestcontainersConfiguration;
import com.fairplay.global.error.BusinessException;
import com.fairplay.global.error.ErrorCode;
import com.fairplay.payment.PaymentService;
import com.fairplay.payment.dto.CreatePaymentRequest;
import com.fairplay.reservation.domain.CloseReason;
import com.fairplay.reservation.domain.ReservationStatus;
import com.fairplay.reservation.dto.AbandonReservationResponse;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * POST /api/reservations/{id}/abandon의 서비스 동작 (docs/api-spec.md 5번 abandon, docs/erd.md 상태 흐름, docs/events.md
 * OfferExpired). 동시 요청 경합은 따로 동시성 테스트에서 본다.
 *
 * <p>커밋·롤백 결과를 확인하므로 테스트 메서드에 @Transactional을 붙이지 않는다.
 */
@SpringBootTest
@Import(TestcontainersConfiguration.class)
class ReservationAbandonIntegrationTest {

  @Autowired ReservationService reservations;
  @Autowired PaymentService payments;
  @Autowired JdbcTemplate jdbc;
  @Autowired TransactionTemplate tx;

  Long user;
  Long otherUser;
  Long slot;
  Long reservation;

  @BeforeEach
  void setUp() {
    clean();
    jdbc.update(
        "INSERT INTO users(email,password_hash,name,terms_agreed_at) VALUES ('abandon@example.com','hash','포기',NOW(6))");
    user = jdbc.queryForObject("SELECT MAX(id) FROM users", Long.class);
    jdbc.update(
        "INSERT INTO users(email,password_hash,name,terms_agreed_at) VALUES ('abandon-other@example.com','hash','다른',NOW(6))");
    otherUser = jdbc.queryForObject("SELECT MAX(id) FROM users", Long.class);
    jdbc.update(
        "INSERT INTO facility(source_key,name,area_name,lat,lng,pay_type,source_updated_at) VALUES ('abandon','시설','중구',37.5,127,'PAID','2026-12-01')");
    jdbc.update(
        "INSERT INTO space(facility_id,name,space_no,sport,weekday_svc_id) SELECT id,'코트',1,'테니스','abandon' FROM facility");
    // 정원 1, 내가 HELD로 잡고 있어 remaining 0
    jdbc.update(
        "INSERT INTO slot(space_id,start_at,end_at,price,capacity,remaining) SELECT id,TIMESTAMP(CURDATE())+INTERVAL 1 DAY+INTERVAL 10 HOUR,TIMESTAMP(CURDATE())+INTERVAL 1 DAY+INTERVAL 12 HOUR,6000,1,0 FROM space");
    slot = jdbc.queryForObject("SELECT id FROM slot", Long.class);
    jdbc.update(
        "INSERT INTO reservation(reservation_no,user_id,slot_id,type,expires_at,status) VALUES ('FP-1205-0045',?,?,'NORMAL',NOW(6)+INTERVAL 10 MINUTE,'HELD')",
        user,
        slot);
    reservation = jdbc.queryForObject("SELECT id FROM reservation", Long.class);
  }

  @AfterEach
  void tearDown() {
    try {
      assertConsistencyQueriesReturnNoRows();
    } finally {
      clean();
    }
  }

  // --- 일반 예약 ---

  @Test
  @DisplayName("기한 전 일반 HELD를 포기하면 EXPIRED·ABANDONED, 자리 +1, 이력 1행이고 이벤트·알림은 없다")
  void abandonsNormalHold() {
    AbandonReservationResponse response = reservations.abandon(user, reservation);

    assertThat(response)
        .isEqualTo(
            new AbandonReservationResponse(
                reservation, ReservationStatus.EXPIRED, CloseReason.ABANDONED));
    assertThat(jdbc.queryForMap("SELECT status,close_reason,closed_at FROM reservation"))
        .containsEntry("status", "EXPIRED")
        .containsEntry("close_reason", "ABANDONED")
        .doesNotContainEntry("closed_at", null);
    assertThat(slotCounters()).containsExactly(1, 0);
    assertThat(histories())
        .containsExactly(List.of("RESERVATION", reservation, "HELD", "EXPIRED", "ABANDONED", ""));
    assertThat(count("outbox")).isZero();
    assertThat(count("notification")).isZero();
  }

  @Test
  @DisplayName("이미 포기한 예약을 다시 포기하면 409 INVALID_STATE이고 자리·이력은 한 번만 바뀐다")
  void secondAbandonIsInvalidState() {
    reservations.abandon(user, reservation);

    assertErrorCode(() -> reservations.abandon(user, reservation), ErrorCode.INVALID_STATE);

    assertThat(slotCounters()).containsExactly(1, 0);
    assertThat(count("status_history")).isEqualTo(1);
  }

  @Test
  @DisplayName("기한이 지난 HELD는 포기하지 않고 409 INVALID_STATE이며 아무것도 바꾸지 않는다(만료 Scheduler가 TIMEOUT으로 처리)")
  void pastDueHoldIsInvalidState() {
    jdbc.update("UPDATE reservation SET expires_at=NOW(6)-INTERVAL 1 SECOND");

    assertErrorCode(() -> reservations.abandon(user, reservation), ErrorCode.INVALID_STATE);

    assertThat(jdbc.queryForObject("SELECT status FROM reservation", String.class))
        .isEqualTo("HELD");
    assertThat(slotCounters()).containsExactly(0, 0);
    assertThat(count("status_history")).isZero();
  }

  @Test
  @DisplayName("DB 기한 정각이면 이미 기한이 지난 것으로 보고 409 INVALID_STATE다")
  void deadlineBoundaryIsInvalidState() {
    tx.executeWithoutResult(
        s -> {
          jdbc.execute("SET timestamp=1800000000");
          try {
            jdbc.update("UPDATE reservation SET expires_at=NOW(6)");
            assertErrorCode(() -> reservations.abandon(user, reservation), ErrorCode.INVALID_STATE);
          } finally {
            jdbc.execute("SET timestamp=0");
          }
          s.setRollbackOnly();
        });
    assertThat(jdbc.queryForObject("SELECT status FROM reservation", String.class))
        .isEqualTo("HELD");
  }

  @Test
  @DisplayName("확정된 예약을 포기하면 409 INVALID_STATE이고 아무것도 바꾸지 않는다")
  void confirmedIsInvalidState() {
    jdbc.update("UPDATE reservation SET status='CONFIRMED',confirmed_at=NOW(6)");

    assertErrorCode(() -> reservations.abandon(user, reservation), ErrorCode.INVALID_STATE);

    assertThat(jdbc.queryForObject("SELECT status FROM reservation", String.class))
        .isEqualTo("CONFIRMED");
    assertThat(slotCounters()).containsExactly(0, 0);
    assertThat(count("status_history")).isZero();
  }

  @Test
  @DisplayName("없는 예약은 404 NOT_FOUND, 남의 예약은 403 FORBIDDEN이고 아무것도 바꾸지 않는다")
  void rejectsMissingAndOthers() {
    assertErrorCode(() -> reservations.abandon(user, reservation + 1000), ErrorCode.NOT_FOUND);
    assertErrorCode(() -> reservations.abandon(otherUser, reservation), ErrorCode.FORBIDDEN);

    assertThat(jdbc.queryForObject("SELECT status FROM reservation", String.class))
        .isEqualTo("HELD");
    assertThat(slotCounters()).containsExactly(0, 0);
  }

  @Test
  @DisplayName("HELD 예약에 결과를 기다리는 결제가 있으면 409 PAYMENT_IN_PROGRESS(data 없음)이고 아무것도 바꾸지 않는다")
  void pendingPaymentIsInProgress() {
    insertPayment("PENDING");

    assertThatThrownBy(() -> reservations.abandon(user, reservation))
        .isInstanceOfSatisfying(
            BusinessException.class,
            e -> {
              assertThat(e.getErrorCode()).isEqualTo(ErrorCode.PAYMENT_IN_PROGRESS);
              assertThat(e.getData()).isNull();
            });

    assertThat(jdbc.queryForObject("SELECT status FROM reservation", String.class))
        .isEqualTo("HELD");
    assertThat(slotCounters()).containsExactly(0, 0);
    assertThat(count("status_history")).isZero();
  }

  @Test
  @DisplayName("결과가 끝난 결제(FAILED)만 있으면 포기할 수 있다")
  void failedPaymentDoesNotBlock() {
    insertPayment("FAILED");

    reservations.abandon(user, reservation);

    assertThat(jdbc.queryForObject("SELECT status FROM reservation", String.class))
        .isEqualTo("EXPIRED");
  }

  @Test
  @DisplayName("HELD가 아니면 결과를 기다리는 결제가 있어도 409 INVALID_STATE다")
  void notHeldWithPendingPaymentIsInvalidState() {
    insertPayment("PENDING");
    jdbc.update(
        "UPDATE reservation SET status='EXPIRED',close_reason='TIMEOUT',closed_at=NOW(6),expires_at=NOW(6)-INTERVAL 1 SECOND");
    jdbc.update("UPDATE slot SET remaining=1");

    assertErrorCode(() -> reservations.abandon(user, reservation), ErrorCode.INVALID_STATE);
  }

  @Test
  @DisplayName("포기한 예약에 결제하면 409 INVALID_STATE이고 결제 결과를 남기지 않는다")
  void paymentAfterAbandonIsInvalidState() {
    reservations.abandon(user, reservation);

    assertErrorCode(
        () ->
            payments.pay(
                user,
                reservation,
                new CreatePaymentRequest("APPROVE", UUID.randomUUID().toString())),
        ErrorCode.INVALID_STATE);

    assertThat(jdbc.queryForObject("SELECT status FROM reservation", String.class))
        .isEqualTo("EXPIRED");
    assertThat(
            jdbc.queryForObject(
                "SELECT COUNT(*) FROM payment WHERE status IN ('APPROVED','PENDING')",
                Integer.class))
        .isZero();
  }

  @Test
  @DisplayName("포기 뒤 같은 날 다른 슬롯을 임시 예약할 수 있다")
  void releasesDailyLimit() {
    reservations.abandon(user, reservation);
    jdbc.update(
        "INSERT INTO slot(space_id,start_at,end_at,price,capacity,remaining) SELECT space_id,start_at+INTERVAL 3 HOUR,end_at+INTERVAL 3 HOUR,6000,1,1 FROM slot WHERE id=?",
        slot);
    Long otherSlot = jdbc.queryForObject("SELECT MAX(id) FROM slot", Long.class);

    reservations.hold(user, otherSlot);

    assertThat(
            jdbc.queryForObject(
                "SELECT COUNT(*) FROM reservation WHERE status='HELD' AND slot_id=?",
                Integer.class,
                otherSlot))
        .isEqualTo(1);
  }

  @Test
  @DisplayName("외부 트랜잭션이 롤백되면 일반 포기의 상태·자리·이력이 함께 복구된다")
  void rollsBackNormalAtomically() {
    tx.executeWithoutResult(
        s -> {
          reservations.abandon(user, reservation);
          s.setRollbackOnly();
        });

    assertThat(jdbc.queryForObject("SELECT status FROM reservation", String.class))
        .isEqualTo("HELD");
    assertThat(slotCounters()).containsExactly(0, 0);
    assertThat(count("status_history")).isZero();
  }

  // --- 승계 예약 ---

  @Test
  @DisplayName(
      "승계 HELD를 포기하면 대기 OFFER_EXPIRED, 승계 대기 자리 +1, OfferExpired, 같은 eventId 이력 2행이고 알림은 없다")
  void abandonsSuccessionHold() {
    Long waitlist = toSuccession();

    AbandonReservationResponse response = reservations.abandon(user, reservation);

    assertThat(response)
        .isEqualTo(
            new AbandonReservationResponse(
                reservation, ReservationStatus.EXPIRED, CloseReason.ABANDONED));
    assertThat(jdbc.queryForMap("SELECT status,close_reason,closed_at FROM reservation"))
        .containsEntry("status", "EXPIRED")
        .containsEntry("close_reason", "ABANDONED")
        .doesNotContainEntry("closed_at", null);
    assertThat(jdbc.queryForMap("SELECT status,closed_at,active_flag FROM waitlist"))
        .containsEntry("status", "OFFER_EXPIRED")
        .containsEntry("active_flag", null)
        .doesNotContainEntry("closed_at", null);
    // 자리는 일반 개방하지 않고 다음 순번 배정을 기다린다
    assertThat(slotCounters()).containsExactly(0, 1);

    var event = jdbc.queryForMap("SELECT event_id,event_type,slot_id,status FROM outbox");
    assertThat(event)
        .containsEntry("event_type", "OfferExpired")
        .containsEntry("status", "PENDING");
    assertThat(((Number) event.get("slot_id")).longValue()).isEqualTo(slot);
    assertThat(
            jdbc.queryForObject(
                "SELECT JSON_EXTRACT(payload,'$.reservationId') = ? AND JSON_EXTRACT(payload,'$.waitlistId') = ? FROM outbox",
                Boolean.class,
                reservation,
                waitlist))
        .isTrue();
    String eventId = (String) event.get("event_id");
    assertThat(histories())
        .containsExactly(
            List.of("RESERVATION", reservation, "HELD", "EXPIRED", "ABANDONED", eventId),
            List.of("WAITLIST", waitlist, "OFFERED", "OFFER_EXPIRED", "ABANDONED", eventId));
    // 포기한 본인에게는 OFFER_EXPIRED 알림을 남기지 않는다 (adr/71)
    assertThat(count("notification")).isZero();
  }

  @Test
  @DisplayName("이미 포기한 승계 예약을 다시 포기하면 409 INVALID_STATE이고 이벤트·자리는 한 번만 바뀐다")
  void secondSuccessionAbandonIsInvalidState() {
    toSuccession();
    reservations.abandon(user, reservation);

    assertErrorCode(() -> reservations.abandon(user, reservation), ErrorCode.INVALID_STATE);

    assertThat(slotCounters()).containsExactly(0, 1);
    assertThat(count("outbox")).isEqualTo(1);
    assertThat(count("status_history")).isEqualTo(2);
  }

  @Test
  @DisplayName("승계 예약의 대기가 OFFERED가 아니면 포기 전체를 롤백한다")
  void rollsBackWhenWaitlistNotOffered() {
    Long waitlist = toSuccession();
    jdbc.update("UPDATE waitlist SET status='WAITING',offered_at=NULL WHERE id=?", waitlist);

    assertErrorCode(() -> reservations.abandon(user, reservation), ErrorCode.INTERNAL_ERROR);

    assertThat(jdbc.queryForObject("SELECT status FROM reservation", String.class))
        .isEqualTo("HELD");
    assertThat(slotCounters()).containsExactly(0, 0);
    for (String table : new String[] {"outbox", "status_history", "notification"}) {
      assertThat(count(table)).as(table).isZero();
    }
  }

  @Test
  @DisplayName("외부 트랜잭션이 롤백되면 승계 포기의 상태·대기·자리·이벤트·이력이 함께 복구된다")
  void rollsBackSuccessionAtomically() {
    Long waitlist = toSuccession();
    tx.executeWithoutResult(
        s -> {
          reservations.abandon(user, reservation);
          s.setRollbackOnly();
        });

    assertThat(jdbc.queryForObject("SELECT status FROM reservation", String.class))
        .isEqualTo("HELD");
    assertThat(
            jdbc.queryForObject("SELECT status FROM waitlist WHERE id=?", String.class, waitlist))
        .isEqualTo("OFFERED");
    assertThat(slotCounters()).containsExactly(0, 0);
    for (String table : new String[] {"outbox", "status_history", "notification"}) {
      assertThat(count(table)).as(table).isZero();
    }
  }

  // --- 준비·확인 ---

  /** 준비한 일반 HELD를 같은 사용자의 OFFERED 대기에 연결된 승계 HELD로 바꾸고 대기 id를 돌려준다. 기한 전이다. */
  Long toSuccession() {
    jdbc.update(
        "INSERT INTO waitlist(user_id,slot_id,status,offered_at) VALUES (?,?,'OFFERED',NOW(6))",
        user,
        slot);
    Long waitlist = jdbc.queryForObject("SELECT id FROM waitlist", Long.class);
    jdbc.update(
        "UPDATE reservation SET type='SUCCESSION',waitlist_id=? WHERE id=?", waitlist, reservation);
    return waitlist;
  }

  void insertPayment(String status) {
    jdbc.update(
        "INSERT INTO payment(reservation_id,idempotency_key,scenario,amount,status,pg_respond_at) VALUES (?,?,?,6000,?,NOW(6)+INTERVAL 30 SECOND)",
        reservation,
        UUID.randomUUID().toString(),
        "PENDING".equals(status) ? "DELAY" : "FAIL",
        status);
  }

  void assertErrorCode(org.assertj.core.api.ThrowableAssert.ThrowingCallable call, ErrorCode code) {
    assertThatThrownBy(call)
        .isInstanceOfSatisfying(
            BusinessException.class, e -> assertThat(e.getErrorCode()).isEqualTo(code));
  }

  /** [remaining, pending_assignment] */
  List<Integer> slotCounters() {
    return jdbc.queryForObject(
        "SELECT remaining,pending_assignment FROM slot WHERE id=?",
        (rs, n) -> List.of(rs.getInt(1), rs.getInt(2)),
        slot);
  }

  /** [target_type, target_id, from_status, to_status, reason, event_id(없으면 "")] */
  List<List<Object>> histories() {
    return jdbc.query(
        "SELECT target_type,target_id,from_status,to_status,reason,event_id FROM status_history ORDER BY id",
        (rs, n) ->
            List.of(
                rs.getString(1),
                rs.getLong(2),
                rs.getString(3),
                rs.getString(4),
                rs.getString(5),
                rs.getString(6) == null ? "" : rs.getString(6)));
  }

  int count(String table) {
    return jdbc.queryForObject("SELECT COUNT(*) FROM " + table, Integer.class);
  }

  /** docs/erd.md 정합성 검사 쿼리 ①·②·③. */
  void assertConsistencyQueriesReturnNoRows() {
    assertThat(
            jdbc.queryForList(
                "SELECT s.id, s.capacity, s.remaining, s.pending_assignment, COUNT(r.id) AS active FROM slot s LEFT JOIN reservation r ON r.slot_id = s.id AND r.status IN ('HELD','CONFIRMED') GROUP BY s.id HAVING s.capacity <> s.remaining + s.pending_assignment + COUNT(r.id)"))
        .as("① 슬롯 자리 수")
        .isEmpty();
    assertThat(
            jdbc.queryForList(
                "SELECT r.user_id, s.slot_date FROM reservation r JOIN slot s ON s.id = r.slot_id WHERE r.status IN ('HELD','CONFIRMED') GROUP BY r.user_id, s.slot_date HAVING COUNT(*) > 1"))
        .as("② 1인 한도")
        .isEmpty();
    assertThat(
            jdbc.queryForList(
                "SELECT w.slot_id FROM waitlist w WHERE w.status = 'OFFERED' GROUP BY w.slot_id HAVING COUNT(*) <> (SELECT COUNT(*) FROM reservation r WHERE r.slot_id = w.slot_id AND r.type = 'SUCCESSION' AND r.status = 'HELD')"))
        .as("③ 중복 승계")
        .isEmpty();
  }

  void clean() {
    for (String table :
        new String[] {
          "status_history",
          "inbox",
          "outbox",
          "notification",
          "payment",
          "reservation",
          "waitlist",
          "favorite",
          "slot",
          "space",
          "facility",
          "users"
        }) jdbc.update("DELETE FROM " + table);
  }
}
