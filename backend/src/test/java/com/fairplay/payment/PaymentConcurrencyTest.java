package com.fairplay.payment;

import static org.assertj.core.api.Assertions.assertThat;

import com.fairplay.TestcontainersConfiguration;
import com.fairplay.global.error.BusinessException;
import com.fairplay.global.error.ErrorCode;
import com.fairplay.global.error.InvalidInputData;
import com.fairplay.global.history.StatusHistoryRecorder;
import com.fairplay.global.history.domain.HistoryTargetType;
import com.fairplay.payment.domain.PaymentStatus;
import com.fairplay.payment.dto.CreatePaymentRequest;
import com.fairplay.payment.dto.PaymentResponse;
import com.fairplay.reservation.domain.ReservationStatus;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionTemplate;

@SpringBootTest
@Import(TestcontainersConfiguration.class)
class PaymentConcurrencyTest {
  @Autowired PaymentService service;
  @Autowired JdbcTemplate jdbc;
  @Autowired TransactionTemplate tx;
  @Autowired StatusHistoryRecorder history;
  Fixture first;

  record Fixture(Long user, Long slot, Long reservation) {}

  record Outcome(PaymentResponse response, ErrorCode error) {}

  @BeforeEach
  void setup() {
    clean();
    jdbc.update(
        "INSERT INTO facility(source_key,name,area_name,lat,lng,pay_type,source_updated_at) VALUES ('payment-race','facility','area',37.5,127,'PAID','2026-12-01')");
    jdbc.update(
        "INSERT INTO space(facility_id,name,space_no,sport,weekday_svc_id) SELECT id,'court',1,'tennis','payment-race' FROM facility");
    first = fixture(1);
  }

  Fixture fixture(int number) {
    jdbc.update(
        "INSERT INTO users(email,password_hash,name,terms_agreed_at) VALUES (?,'hash','payer',NOW(6))",
        "race" + number + "@example.com");
    Long user =
        jdbc.queryForObject(
            "SELECT id FROM users WHERE email=?", Long.class, "race" + number + "@example.com");
    jdbc.update(
        "INSERT INTO slot(space_id,start_at,end_at,price,capacity,remaining) SELECT id,NOW(6)+INTERVAL ? DAY,NOW(6)+INTERVAL ? DAY+INTERVAL 2 HOUR,6000,1,0 FROM space",
        number,
        number);
    Long slot = jdbc.queryForObject("SELECT MAX(id) FROM slot", Long.class);
    jdbc.update(
        "INSERT INTO reservation(reservation_no,user_id,slot_id,type,expires_at,status) VALUES (?,?,?,'NORMAL',NOW(6)+INTERVAL 10 MINUTE,'HELD')",
        "FP-RACE-" + number,
        user,
        slot);
    return new Fixture(
        user, slot, jdbc.queryForObject("SELECT MAX(id) FROM reservation", Long.class));
  }

  @AfterEach
  void clean() {
    for (String table :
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
            "users")) jdbc.update("DELETE FROM " + table);
  }

  @Test
  @DisplayName("같은 키로 동시에 승인하면 결제와 확정 이력이 한 번만 생긴다")
  void sameKey() throws Exception {
    String key = UUID.randomUUID().toString();
    List<Callable<Outcome>> calls = new ArrayList<>();
    for (int i = 0; i < 10; i++) calls.add(() -> pay(first, "APPROVE", key));
    var results = race(calls);
    assertThat(results).allSatisfy(r -> assertThat(r.error()).isNull());
    assertThat(results).extracting(Outcome::response).containsOnly(results.getFirst().response());
    assertThat(count("payment")).isEqualTo(1);
    assertThat(count("status_history")).isEqualTo(3);
    assertThat(state(first)).isEqualTo("CONFIRMED");
    consistent();
  }

  @Test
  @DisplayName("다른 키로 동시에 승인하면 한 건만 승인하고 나머지는 기록 없이 거절한다")
  void differentKeys() throws Exception {
    var results =
        race(
            List.of(
                () -> pay(first, "APPROVE", UUID.randomUUID().toString()),
                () -> pay(first, "APPROVE", UUID.randomUUID().toString())));
    assertThat(results.stream().filter(r -> r.response() != null).count()).isEqualTo(1);
    assertThat(results.stream().filter(r -> r.error() == ErrorCode.INVALID_STATE).count())
        .isEqualTo(1);
    assertThat(count("payment")).isEqualTo(1);
    assertThat(count("status_history")).isEqualTo(3);
    assertThat(state(first)).isEqualTo("CONFIRMED");
    consistent();
  }

  @Test
  @DisplayName("다른 사용자와 예약이 같은 키로 경합하면 한 건만 만들고 키 오류를 반환한다")
  void otherUsersSameKey() throws Exception {
    Fixture second = fixture(2);
    String key = UUID.randomUUID().toString();
    var results =
        race(List.of(() -> pay(first, "APPROVE", key), () -> pay(second, "APPROVE", key)));
    assertThat(results.stream().filter(r -> r.response() != null).count()).isEqualTo(1);
    assertThat(results.stream().filter(r -> r.error() == ErrorCode.INVALID_INPUT).count())
        .isEqualTo(1);
    assertThat(count("payment")).isEqualTo(1);
    assertThat(
            jdbc.queryForObject(
                "SELECT COUNT(*) FROM reservation WHERE status='CONFIRMED'", Integer.class))
        .isEqualTo(1);
    assertThat(count("status_history")).isEqualTo(3);
    consistent();
  }

  @Test
  @DisplayName("승인과 실패가 경합하면 확정은 한 번이고 실패 기록은 처리 순서에 맞는다")
  void approveAndFail() throws Exception {
    var results =
        race(
            List.of(
                () -> pay(first, "APPROVE", UUID.randomUUID().toString()),
                () -> pay(first, "FAIL", UUID.randomUUID().toString())));
    assertThat(results.getFirst().response().status()).isEqualTo(PaymentStatus.APPROVED);
    Outcome failed = results.get(1);
    if (failed.error() == null) {
      assertThat(failed.response().status()).isEqualTo(PaymentStatus.FAILED);
      assertThat(count("payment")).isEqualTo(2);
      assertThat(count("status_history")).isEqualTo(5);
    } else {
      assertThat(failed.error()).isEqualTo(ErrorCode.INVALID_STATE);
      assertThat(count("payment")).isEqualTo(1);
      assertThat(count("status_history")).isEqualTo(3);
    }
    assertThat(
            jdbc.queryForObject(
                "SELECT COUNT(*) FROM payment WHERE status='APPROVED'", Integer.class))
        .isEqualTo(1);
    assertThat(state(first)).isEqualTo("CONFIRMED");
    consistent();
  }

  @Test
  @DisplayName("승인이 만료보다 먼저 잠금을 얻으면 만료는 자리를 복원하지 않는다")
  void approvalWinsExpiry() throws Exception {
    expiryRace(true);
  }

  @Test
  @DisplayName("만료가 승인보다 먼저 잠금을 얻으면 승인 결제 없이 자리만 복원한다")
  void expiryWinsApproval() throws Exception {
    expiryRace(false);
  }

  void expiryRace(boolean approveFirst) throws Exception {
    jdbc.update(
        "UPDATE reservation SET expires_at=FROM_UNIXTIME(1800000001) WHERE id=?",
        first.reservation());
    CountDownLatch ownerLocked = new CountDownLatch(1);
    CountDownLatch contenderReady = new CountDownLatch(1);
    Callable<Outcome> owner =
        () ->
            tx.execute(
                s -> {
                  lock(first);
                  ownerLocked.countDown();
                  await(contenderReady);
                  return timedAction(approveFirst);
                });
    Callable<Outcome> contender =
        () -> {
          await(ownerLocked);
          contenderReady.countDown();
          return tx.execute(s -> timedAction(!approveFirst));
        };
    var results = race(List.of(owner, contender));
    Outcome approval = results.get(approveFirst ? 0 : 1);
    assertThat(state(first)).isEqualTo(approveFirst ? "CONFIRMED" : "EXPIRED");
    assertThat(count("payment")).isEqualTo(approveFirst ? 1 : 0);
    assertThat(count("status_history")).isEqualTo(approveFirst ? 3 : 1);
    assertThat(
            jdbc.queryForObject(
                "SELECT remaining FROM slot WHERE id=?", Integer.class, first.slot()))
        .isEqualTo(approveFirst ? 0 : 1);
    if (approveFirst) assertThat(approval.response().status()).isEqualTo(PaymentStatus.APPROVED);
    else assertThat(approval.error()).isEqualTo(ErrorCode.PAYMENT_EXPIRED);
    consistent();
  }

  Outcome timedAction(boolean approve) {
    jdbc.execute("SET timestamp=" + (approve ? "1800000000" : "1800000002"));
    try {
      if (approve)
        return new Outcome(
            service.pay(
                first.user(),
                first.reservation(),
                new CreatePaymentRequest("APPROVE", UUID.randomUUID().toString())),
            null);
      lock(first);
      int changed =
          jdbc.update(
              "UPDATE reservation SET status='EXPIRED',close_reason='TIMEOUT',closed_at=NOW(6) WHERE id=? AND status='HELD' AND expires_at<=NOW(6)",
              first.reservation());
      if (changed == 1) {
        assertThat(
                jdbc.update(
                    "UPDATE slot SET remaining=remaining+1 WHERE id=? AND remaining+pending_assignment<capacity",
                    first.slot()))
            .isEqualTo(1);
        history.record(
            HistoryTargetType.RESERVATION,
            first.reservation(),
            ReservationStatus.HELD,
            ReservationStatus.EXPIRED,
            "TIMEOUT");
      }
      return new Outcome(null, null);
    } finally {
      jdbc.execute("SET timestamp=0");
    }
  }

  void lock(Fixture f) {
    jdbc.queryForObject("SELECT id FROM users WHERE id=? FOR UPDATE", Long.class, f.user());
    jdbc.queryForObject("SELECT id FROM slot WHERE id=? FOR UPDATE", Long.class, f.slot());
    jdbc.queryForObject(
        "SELECT id FROM reservation WHERE id=? FOR UPDATE", Long.class, f.reservation());
  }

  @Test
  @DisplayName("환불과 취소 후 같은 키를 재요청하면 최초 응답만 반환하고 기록은 바꾸지 않는다")
  void refundedReplay() {
    String key = UUID.randomUUID().toString();
    var original =
        service.pay(first.user(), first.reservation(), new CreatePaymentRequest("APPROVE", key));
    tx.executeWithoutResult(
        s -> {
          lock(first);
          assertThat(
                  jdbc.update(
                      "UPDATE reservation SET status='CANCELLED',close_reason='USER_CANCEL',closed_at=NOW(6) WHERE id=? AND status='CONFIRMED'",
                      first.reservation()))
              .isEqualTo(1);
          assertThat(
                  jdbc.update(
                      "UPDATE payment SET status='REFUNDED',refunded_at=NOW(6),refund_reason='RESERVATION_CANCELLED' WHERE id=? AND status='APPROVED'",
                      original.paymentId()))
              .isEqualTo(1);
          jdbc.update(
              "UPDATE slot SET pending_assignment=pending_assignment+1 WHERE id=?", first.slot());
          history.record(
              HistoryTargetType.RESERVATION,
              first.reservation(),
              ReservationStatus.CONFIRMED,
              ReservationStatus.CANCELLED,
              "USER_CANCEL");
          history.record(
              HistoryTargetType.PAYMENT,
              original.paymentId(),
              PaymentStatus.APPROVED,
              PaymentStatus.REFUNDED,
              "RESERVATION_CANCELLED");
        });
    var before = jdbc.queryForList("SELECT * FROM payment");
    var reservationBefore = jdbc.queryForList("SELECT * FROM reservation");
    var histories = jdbc.queryForList("SELECT * FROM status_history ORDER BY id");
    assertThat(
            service.pay(
                first.user(), first.reservation(), new CreatePaymentRequest("APPROVE", key)))
        .isEqualTo(original);
    assertThat(jdbc.queryForList("SELECT * FROM payment")).isEqualTo(before);
    assertThat(jdbc.queryForList("SELECT * FROM reservation")).isEqualTo(reservationBefore);
    assertThat(jdbc.queryForList("SELECT * FROM status_history ORDER BY id")).isEqualTo(histories);
    consistent();
  }

  Outcome pay(Fixture f, String scenario, String key) {
    try {
      return new Outcome(
          service.pay(f.user(), f.reservation(), new CreatePaymentRequest(scenario, key)), null);
    } catch (BusinessException e) {
      if (e.getErrorCode() == ErrorCode.INVALID_INPUT)
        assertThat(((InvalidInputData) e.getData()).fields())
            .extracting(InvalidInputData.FieldMessage::field)
            .containsExactly("idempotencyKey");
      return new Outcome(null, e.getErrorCode());
    }
  }

  List<Outcome> race(List<Callable<Outcome>> calls) throws Exception {
    CountDownLatch ready = new CountDownLatch(calls.size());
    CountDownLatch start = new CountDownLatch(1);
    try (var executor = Executors.newFixedThreadPool(calls.size())) {
      var futures = new ArrayList<java.util.concurrent.Future<Outcome>>();
      for (var call : calls)
        futures.add(
            executor.submit(
                () -> {
                  ready.countDown();
                  await(start);
                  try {
                    return call.call();
                  } catch (BusinessException e) {
                    // 외부 테스트 트랜잭션이 롤백된 다음 비즈니스 결과로 변환한다.
                    return new Outcome(null, e.getErrorCode());
                  }
                }));
      await(ready);
      start.countDown();
      var results = new ArrayList<Outcome>();
      for (var future : futures) results.add(future.get(30, TimeUnit.SECONDS));
      return results;
    }
  }

  static void await(CountDownLatch latch) {
    try {
      assertThat(latch.await(20, TimeUnit.SECONDS)).isTrue();
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new AssertionError(e);
    }
  }

  int count(String table) {
    return jdbc.queryForObject("SELECT COUNT(*) FROM " + table, Integer.class);
  }

  String state(Fixture f) {
    return jdbc.queryForObject(
        "SELECT status FROM reservation WHERE id=?", String.class, f.reservation());
  }

  void consistent() {
    assertThat(
            jdbc.queryForList(
                "SELECT s.id FROM slot s LEFT JOIN reservation r ON r.slot_id=s.id AND r.status IN ('HELD','CONFIRMED') GROUP BY s.id HAVING MAX(s.capacity)<>MAX(s.remaining)+MAX(s.pending_assignment)+COUNT(r.id)"))
        .isEmpty();
    assertThat(
            jdbc.queryForList(
                "SELECT r.user_id,s.slot_date FROM reservation r JOIN slot s ON s.id=r.slot_id WHERE r.status IN ('HELD','CONFIRMED') GROUP BY r.user_id,s.slot_date HAVING COUNT(*)>1"))
        .isEmpty();
    assertThat(
            jdbc.queryForList(
                "SELECT w.slot_id FROM waitlist w WHERE w.status='OFFERED' GROUP BY w.slot_id HAVING COUNT(*)<>(SELECT COUNT(*) FROM reservation r WHERE r.slot_id=w.slot_id AND r.type='SUCCESSION' AND r.status='HELD')"))
        .isEmpty();
  }
}
