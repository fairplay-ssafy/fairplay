package com.fairplay.payment;

import static org.assertj.core.api.Assertions.*;

import com.fairplay.TestcontainersConfiguration;
import com.fairplay.global.error.*;
import com.fairplay.payment.domain.PaymentStatus;
import com.fairplay.payment.dto.*;
import java.util.*;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionTemplate;

@SpringBootTest
@Import(TestcontainersConfiguration.class)
class PaymentServiceIntegrationTest {
  @Autowired PaymentService service;
  @Autowired JdbcTemplate jdbc;
  @Autowired TransactionTemplate tx;
  Long user, other, slot, reservation;

  @BeforeEach
  void setup() {
    clean();
    jdbc.update(
        "INSERT INTO users(email,password_hash,name,terms_agreed_at) VALUES ('pay@example.com','hash','??',NOW(6)),('otherpay@example.com','hash','??',NOW(6))");
    user = jdbc.queryForObject("SELECT id FROM users WHERE email='pay@example.com'", Long.class);
    other =
        jdbc.queryForObject("SELECT id FROM users WHERE email='otherpay@example.com'", Long.class);
    jdbc.update(
        "INSERT INTO facility(source_key,name,area_name,lat,lng,pay_type,source_updated_at) VALUES ('pay','??','??',37.5,127,'PAID','2026-12-01')");
    jdbc.update(
        "INSERT INTO space(facility_id,name,space_no,sport,weekday_svc_id) SELECT id,'??',1,'???','pay' FROM facility");
    jdbc.update(
        "INSERT INTO slot(space_id,start_at,end_at,price,capacity,remaining) SELECT id,NOW(6)+INTERVAL 1 DAY,NOW(6)+INTERVAL 1 DAY+INTERVAL 2 HOUR,6000,1,0 FROM space");
    slot = jdbc.queryForObject("SELECT id FROM slot", Long.class);
    jdbc.update(
        "INSERT INTO reservation(reservation_no,user_id,slot_id,type,expires_at,status) VALUES ('FP-1205-0001',?,?,'NORMAL',NOW(6)+INTERVAL 10 MINUTE,'HELD')",
        user,
        slot);
    reservation = jdbc.queryForObject("SELECT id FROM reservation", Long.class);
  }

  @AfterEach
  void cleanup() {
    clean();
  }

  @Test
  @DisplayName("다른 예약의 멱등 키는 입력 오류로 거절한다")
  void otherReservationKey() {
    var req = request("FAIL");
    service.pay(user, reservation, req);
    jdbc.update(
        "INSERT INTO slot(space_id,start_at,end_at,price,capacity,remaining) SELECT space_id,start_at+INTERVAL 1 DAY,end_at+INTERVAL 1 DAY,6000,1,0 FROM slot WHERE id=?",
        slot);
    Long nextSlot = jdbc.queryForObject("SELECT MAX(id) FROM slot", Long.class);
    jdbc.update(
        "INSERT INTO reservation(reservation_no,user_id,slot_id,type,expires_at,status) VALUES ('FP-1205-0002',?,?,'NORMAL',NOW(6)+INTERVAL 10 MINUTE,'HELD')",
        user,
        nextSlot);
    Long next = jdbc.queryForObject("SELECT MAX(id) FROM reservation", Long.class);
    assertThatThrownBy(() -> service.pay(user, next, req))
        .isInstanceOfSatisfying(
            BusinessException.class,
            e -> {
              assertThat(e.getErrorCode()).isEqualTo(ErrorCode.INVALID_INPUT);
              assertThat(((InvalidInputData) e.getData()).fields())
                  .extracting(InvalidInputData.FieldMessage::field)
                  .containsExactly("idempotencyKey");
            });
    assertThat(count("payment")).isEqualTo(1);
  }

  @Test
  @DisplayName("취소된 예약은 결제 행 없이 거절한다")
  void cancelled() {
    jdbc.update(
        "UPDATE reservation SET status='CANCELLED', close_reason='USER_CANCEL',closed_at=NOW(6)");
    error(() -> service.pay(user, reservation, request("FAIL")), ErrorCode.INVALID_STATE);
    assertThat(count("payment")).isZero();
  }

  @Test
  @DisplayName("DB 기한 1마이크로초 전이면 승인한다")
  void beforeBoundary() {
    tx.executeWithoutResult(
        s -> {
          jdbc.execute("SET timestamp=1800000000");
          try {
            jdbc.update("UPDATE reservation SET expires_at=NOW(6)+INTERVAL 1 MICROSECOND");
            assertThat(service.pay(user, reservation, request("APPROVE")).status())
                .isEqualTo(PaymentStatus.APPROVED);
          } finally {
            jdbc.execute("SET timestamp=0");
          }
          s.setRollbackOnly();
        });
  }

  void clean() {
    for (String t :
        List.of(
            "inbox",
            "outbox",
            "notification",
            "payment",
            "status_history",
            "reservation",
            "waitlist",
            "favorite",
            "slot",
            "space",
            "facility",
            "users")) jdbc.update("DELETE FROM " + t);
  }

  CreatePaymentRequest request(String scenario) {
    return new CreatePaymentRequest(scenario, UUID.randomUUID().toString());
  }

  int count(String t) {
    return jdbc.queryForObject("SELECT COUNT(*) FROM " + t, Integer.class);
  }

  String state() {
    return jdbc.queryForObject(
        "SELECT status FROM reservation WHERE id=?", String.class, reservation);
  }

  void error(Runnable call, ErrorCode code) {
    assertThatThrownBy(call::run)
        .isInstanceOfSatisfying(
            BusinessException.class, e -> assertThat(e.getErrorCode()).isEqualTo(code));
  }

  @Test
  @DisplayName("승인은 예약과 결제 및 이력을 원자적으로 확정한다")
  void approve() {
    var r = service.pay(user, reservation, request("APPROVE"));
    assertThat(r.status()).isEqualTo(PaymentStatus.APPROVED);
    assertThat(r.expiresAt()).isNull();
    assertThat(state()).isEqualTo("CONFIRMED");
    assertThat(count("payment")).isEqualTo(1);
    assertThat(count("status_history")).isEqualTo(3);
    assertThat(
            jdbc.queryForObject("SELECT confirmed_at IS NOT NULL FROM reservation", Boolean.class))
        .isTrue();
  }

  @Test
  @DisplayName("실패는 기한과 HELD를 유지하며 재결제가 가능하다")
  void retry() {
    String expiry =
        jdbc.queryForObject("SELECT CAST(expires_at AS CHAR) FROM reservation", String.class);
    var failed = service.pay(user, reservation, request("FAIL"));
    assertThat(failed.status()).isEqualTo(PaymentStatus.FAILED);
    assertThat(failed.expiresAt()).isNotNull();
    assertThat(state()).isEqualTo("HELD");
    assertThat(
            jdbc.queryForObject("SELECT CAST(expires_at AS CHAR) FROM reservation", String.class))
        .isEqualTo(expiry);
    service.pay(user, reservation, request("APPROVE"));
    assertThat(count("payment")).isEqualTo(2);
  }

  @Test
  @DisplayName("같은 키는 확정 뒤에도 최초 응답을 유지한다")
  void replay() {
    var req = request("FAIL");
    var first = service.pay(user, reservation, req);
    service.pay(user, reservation, request("APPROVE"));
    assertThat(service.pay(user, reservation, req)).isEqualTo(first);
    assertThat(count("payment")).isEqualTo(2);
  }

  @Test
  @DisplayName("확정 뒤 새 요청은 결제 행 없이 거절한다")
  void confirmed() {
    service.pay(user, reservation, request("APPROVE"));
    error(() -> service.pay(user, reservation, request("FAIL")), ErrorCode.INVALID_STATE);
    assertThat(count("payment")).isEqualTo(1);
  }

  @Test
  @DisplayName("기한 지난 HELD는 결제와 이력 없이 거절한다")
  void expired() {
    jdbc.update("UPDATE reservation SET expires_at=NOW(6)-INTERVAL 1 SECOND");
    assertThatThrownBy(() -> service.pay(user, reservation, request("APPROVE")))
        .isInstanceOfSatisfying(
            BusinessException.class,
            e -> {
              assertThat(e.getErrorCode()).isEqualTo(ErrorCode.PAYMENT_EXPIRED);
              assertThat(e.getMessage()).isEqualTo(ErrorCode.PAYMENT_EXPIRED.getMessage());
            });
    assertThat(count("payment")).isZero();
    assertThat(count("status_history")).isZero();
  }

  @Test
  @DisplayName("기한 정각은 DB 시각으로 거절한다")
  void boundary() {
    tx.executeWithoutResult(
        s -> {
          jdbc.execute("SET timestamp=1800000000");
          try {
            jdbc.update("UPDATE reservation SET expires_at=NOW(6)");
            error(() -> service.pay(user, reservation, request("FAIL")), ErrorCode.PAYMENT_EXPIRED);
          } finally {
            jdbc.execute("SET timestamp=0");
          }
          s.setRollbackOnly();
        });
    assertThat(count("payment")).isZero();
  }

  @Test
  @DisplayName("무료 예약과 DELAY는 결제 기록 없이 거절한다")
  void unsupported() {
    jdbc.update("UPDATE slot SET price=0");
    error(() -> service.pay(user, reservation, request("APPROVE")), ErrorCode.INVALID_STATE);
    error(() -> service.pay(user, reservation, request("DELAY")), ErrorCode.INVALID_STATE);
    assertThat(count("payment")).isZero();
  }

  @Test
  @DisplayName("남의 예약과 없는 예약은 접근을 거절한다")
  void ownership() {
    error(() -> service.pay(other, reservation, request("APPROVE")), ErrorCode.FORBIDDEN);
    error(() -> service.pay(user, Long.MAX_VALUE, request("APPROVE")), ErrorCode.NOT_FOUND);
    assertThat(count("payment")).isZero();
  }

  @Test
  @DisplayName("승계 승인 시 OFFERED를 ASSIGNED로 바꾸고 이력을 남긴다")
  void succession() {
    jdbc.update(
        "INSERT INTO waitlist(user_id,slot_id,status,offered_at) VALUES (?,?,'OFFERED',NOW(6))",
        user,
        slot);
    jdbc.update("UPDATE reservation SET type='SUCCESSION',waitlist_id=(SELECT id FROM waitlist)");
    service.pay(user, reservation, request("APPROVE"));
    assertThat(jdbc.queryForObject("SELECT status FROM waitlist", String.class))
        .isEqualTo("ASSIGNED");
    assertThat(count("status_history")).isEqualTo(4);
  }

  @Test
  @DisplayName("연결 대기가 OFFERED가 아니면 승인 전체를 롤백한다")
  void atomic() {
    jdbc.update("INSERT INTO waitlist(user_id,slot_id,status) VALUES (?,?,'WAITING')", user, slot);
    jdbc.update("UPDATE reservation SET type='SUCCESSION',waitlist_id=(SELECT id FROM waitlist)");
    error(() -> service.pay(user, reservation, request("APPROVE")), ErrorCode.INVALID_STATE);
    assertThat(state()).isEqualTo("HELD");
    assertThat(count("payment")).isZero();
    assertThat(count("status_history")).isZero();
  }

  @Autowired DelayedPaymentService delayed;
  @Autowired PaymentQueryService query;

  @Test
  @DisplayName("지연 승인은 확정하고 같은 키는 최초 PENDING을 재현한다")
  void delayedApproval() {
    var req = request("DELAY");
    var first = service.pay(user, reservation, req);
    assertThat(first.status()).isEqualTo(PaymentStatus.PENDING);
    error(() -> service.pay(user, reservation, request("APPROVE")), ErrorCode.PAYMENT_IN_PROGRESS);
    assertThat(count("payment")).isEqualTo(1);
    delayed.process(first.paymentId());
    assertThat(query.get(user, first.paymentId()).status()).isEqualTo(PaymentStatus.PENDING);
    jdbc.update("UPDATE payment SET pg_respond_at=NOW(6)-INTERVAL 1 SECOND");
    delayed.process(first.paymentId());
    assertThat(query.get(user, first.paymentId()).status()).isEqualTo(PaymentStatus.APPROVED);
    assertThat(state()).isEqualTo("CONFIRMED");
    assertThat(service.pay(user, reservation, req)).isEqualTo(first);
    delayed.process(first.paymentId());
    assertThat(count("status_history")).isEqualTo(4);
    error(() -> query.get(other, first.paymentId()), ErrorCode.FORBIDDEN);
    error(() -> query.get(user, Long.MAX_VALUE), ErrorCode.NOT_FOUND);
  }

  @Test
  @DisplayName("기한 뒤 HELD 승인은 환불하고 알림은 한 번 생성한다")
  void delayedRefund() {
    var first = service.pay(user, reservation, request("DELAY"));
    jdbc.update("UPDATE payment SET pg_respond_at=NOW(6)-INTERVAL 1 SECOND");
    jdbc.update("UPDATE reservation SET expires_at=NOW(6)-INTERVAL 1 SECOND");
    delayed.process(first.paymentId());
    var result = query.get(user, first.paymentId());
    assertThat(result.status()).isEqualTo(PaymentStatus.REFUNDED);
    assertThat(result.refundReason()).isEqualTo("LATE_APPROVAL");
    assertThat(result.refundedAt()).isNotNull();
    assertThat(result.respondedAt()).isNotNull();
    assertThat(state()).isEqualTo("HELD");
    delayed.process(first.paymentId());
    assertThat(count("notification")).isEqualTo(1);
    assertThat(count("status_history")).isEqualTo(3);
  }

  @Autowired com.fairplay.reservation.ReservationExpiryService expiry;
  @Autowired com.fairplay.waitlist.SuccessionService succession;

  @Test
  @DisplayName(
      "1순위 승계가 만료되어 2순위가 배정되면 2순위 결제는 CONFIRMED·ASSIGNED, 1순위 결제는 PAYMENT_EXPIRED(SUCCESSION)다")
  void paysNextAfterOfferExpired() {
    // user가 1순위로 배정받았지만 결제 기한이 지났고, other가 2순위로 기다린다
    jdbc.update(
        "INSERT INTO waitlist(user_id,slot_id,status,offered_at,created_at) VALUES (?,?,'OFFERED',NOW(6)-INTERVAL 11 MINUTE,NOW(6)-INTERVAL 1 HOUR)",
        user,
        slot);
    Long firstWaitlist = jdbc.queryForObject("SELECT id FROM waitlist", Long.class);
    jdbc.update(
        "UPDATE reservation SET type='SUCCESSION',waitlist_id=?,expires_at=NOW(6)-INTERVAL 1 SECOND",
        firstWaitlist);
    jdbc.update("INSERT INTO waitlist(user_id,slot_id,status) VALUES (?,?,'WAITING')", other, slot);
    Long secondWaitlist =
        jdbc.queryForObject("SELECT id FROM waitlist WHERE user_id=?", Long.class, other);

    expiry.expire(reservation);
    UUID eventId =
        UUID.fromString(jdbc.queryForObject("SELECT event_id FROM outbox", String.class));
    tx.executeWithoutResult(
        s -> succession.assignAfterOfferExpired(eventId, slot, reservation, firstWaitlist));
    assertSlotAndSuccessionConsistent();

    Long next =
        jdbc.queryForObject(
            "SELECT id FROM reservation WHERE user_id=? AND type='SUCCESSION' AND status='HELD'",
            Long.class,
            other);
    assertThat(service.pay(other, next, request("APPROVE")).status())
        .isEqualTo(PaymentStatus.APPROVED);

    assertThat(jdbc.queryForObject("SELECT status FROM reservation WHERE id=?", String.class, next))
        .isEqualTo("CONFIRMED");
    assertThat(
            jdbc.queryForObject(
                "SELECT status FROM waitlist WHERE id=?", String.class, secondWaitlist))
        .isEqualTo("ASSIGNED");
    assertThat(
            jdbc.queryForObject(
                "SELECT status FROM waitlist WHERE id=?", String.class, firstWaitlist))
        .isEqualTo("OFFER_EXPIRED");
    assertThat(
            jdbc.queryForObject(
                "SELECT COUNT(*) FROM status_history WHERE target_type='WAITLIST' AND target_id=? AND from_status='OFFERED' AND to_status='ASSIGNED'",
                Integer.class,
                secondWaitlist))
        .isEqualTo(1);
    assertThat(jdbc.queryForObject("SELECT pending_assignment FROM slot", Integer.class)).isZero();

    assertThatThrownBy(() -> service.pay(user, reservation, request("APPROVE")))
        .isInstanceOfSatisfying(
            BusinessException.class,
            e -> {
              assertThat(e.getErrorCode()).isEqualTo(ErrorCode.PAYMENT_EXPIRED);
              assertThat(((PaymentService.ExpiredData) e.getData()).type())
                  .isEqualTo(com.fairplay.reservation.domain.ReservationType.SUCCESSION);
              assertThat(e.getMessage()).isEqualTo("결제 기한이 지났어요. 자리는 다음 대기자에게 넘어갔어요");
            });
    assertThat(
            jdbc.queryForObject(
                "SELECT COUNT(*) FROM payment WHERE reservation_id=?", Integer.class, reservation))
        .isZero();
    assertSlotAndSuccessionConsistent();
  }

  /** docs/erd.md 정합성 검사 쿼리 ①·③. */
  void assertSlotAndSuccessionConsistent() {
    assertThat(
            jdbc.queryForList(
                "SELECT s.id, s.capacity, s.remaining, s.pending_assignment, COUNT(r.id) AS active FROM slot s LEFT JOIN reservation r ON r.slot_id = s.id AND r.status IN ('HELD','CONFIRMED') GROUP BY s.id HAVING s.capacity <> s.remaining + s.pending_assignment + COUNT(r.id)"))
        .as("① 슬롯 자리 수")
        .isEmpty();
    assertThat(
            jdbc.queryForList(
                "SELECT w.slot_id FROM waitlist w WHERE w.status = 'OFFERED' GROUP BY w.slot_id HAVING COUNT(*) <> (SELECT COUNT(*) FROM reservation r WHERE r.slot_id = w.slot_id AND r.type = 'SUCCESSION' AND r.status = 'HELD')"))
        .as("③ 중복 승계")
        .isEmpty();
  }
}
