package com.fairplay.reservation;

import static org.assertj.core.api.Assertions.assertThat;

import com.fairplay.TestcontainersConfiguration;
import com.fairplay.global.error.BusinessException;
import com.fairplay.global.error.ErrorCode;
import com.fairplay.payment.PaymentService;
import com.fairplay.payment.dto.CreatePaymentRequest;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionTemplate;

@SpringBootTest(properties = "fairplay.scheduling.enabled=false")
@Import(TestcontainersConfiguration.class)
class ReservationExpiryConcurrencyTest {
  @Autowired ReservationExpiryService expiry;
  @Autowired PaymentService payments;
  @Autowired JdbcTemplate jdbc;
  @Autowired TransactionTemplate tx;
  Long user, slot, reservation;

  @BeforeEach
  void setup() {
    clean();
    jdbc.update(
        "INSERT INTO users(email,password_hash,name,terms_agreed_at) VALUES ('expiry-race@example.com','hash','만료경합',NOW(6))");
    user = jdbc.queryForObject("SELECT id FROM users", Long.class);
    jdbc.update(
        "INSERT INTO facility(source_key,name,area_name,lat,lng,pay_type,source_updated_at) VALUES ('expiry-race','시설','중구',37.5,127,'PAID','2026-12-01')");
    jdbc.update(
        "INSERT INTO space(facility_id,name,space_no,sport,weekday_svc_id) SELECT id,'코트',1,'테니스','expiry-race' FROM facility");
    jdbc.update(
        "INSERT INTO slot(space_id,start_at,end_at,price,capacity,remaining) SELECT id,NOW(6)+INTERVAL 1 DAY,NOW(6)+INTERVAL 1 DAY+INTERVAL 2 HOUR,6000,1,0 FROM space");
    slot = jdbc.queryForObject("SELECT id FROM slot", Long.class);
    jdbc.update(
        "INSERT INTO reservation(reservation_no,user_id,slot_id,type,expires_at,status) VALUES ('FP-EXPIRY-RACE',?,?,'NORMAL',FROM_UNIXTIME(1800000001),'HELD')",
        user,
        slot);
    reservation = jdbc.queryForObject("SELECT id FROM reservation", Long.class);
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
  @DisplayName("실제 결제 승인이 만료보다 먼저 잠금을 얻으면 확정만 반영한다")
  void approvalWins() throws Exception {
    orderedRace(true);
  }

  @Test
  @DisplayName("실제 만료가 승인보다 먼저 잠금을 얻으면 TIMEOUT과 자리 반환만 반영한다")
  void expiryWins() throws Exception {
    orderedRace(false);
  }

  void orderedRace(boolean approveFirst) throws Exception {
    CountDownLatch locked = new CountDownLatch(1);
    CountDownLatch contenderReady = new CountDownLatch(1);
    Callable<ErrorCode> owner =
        () ->
            tx.execute(
                s -> {
                  jdbc.queryForObject(
                      "SELECT id FROM users WHERE id=? FOR UPDATE", Long.class, user);
                  locked.countDown();
                  await(contenderReady);
                  return timedAction(approveFirst);
                });
    Callable<ErrorCode> contender =
        () -> {
          await(locked);
          contenderReady.countDown();
          return tx.execute(s -> timedAction(!approveFirst));
        };
    var results = race(List.of(owner, contender));
    assertThat(results.getFirst()).isNull();
    assertThat(results.get(1))
        .isEqualTo(approveFirst ? ErrorCode.INVALID_STATE : ErrorCode.PAYMENT_EXPIRED);
    assertThat(jdbc.queryForObject("SELECT status FROM reservation", String.class))
        .isEqualTo(approveFirst ? "CONFIRMED" : "EXPIRED");
    assertThat(jdbc.queryForObject("SELECT close_reason FROM reservation", String.class))
        .isEqualTo(approveFirst ? null : "TIMEOUT");
    assertThat(jdbc.queryForObject("SELECT remaining FROM slot", Integer.class))
        .isEqualTo(approveFirst ? 0 : 1);
    assertThat(count("payment")).isEqualTo(approveFirst ? 1 : 0);
    assertThat(count("status_history")).isEqualTo(approveFirst ? 3 : 1);
    assertThat(
            jdbc.queryForObject(
                "SELECT COUNT(*) FROM status_history WHERE target_type='RESERVATION' AND to_status='EXPIRED' AND reason='TIMEOUT'",
                Integer.class))
        .isEqualTo(approveFirst ? 0 : 1);
    if (approveFirst)
      assertThat(jdbc.queryForObject("SELECT status FROM payment", String.class))
          .isEqualTo("APPROVED");
    consistent();
  }

  ErrorCode timedAction(boolean approve) {
    // 두 세션의 DB 시각을 기한 앞/정각으로 고정해 sleep 없이 두 잠금 순서를 검증한다.
    jdbc.execute("SET timestamp=" + (approve ? "1800000000" : "1800000001"));
    try {
      if (approve)
        payments.pay(
            user, reservation, new CreatePaymentRequest("APPROVE", UUID.randomUUID().toString()));
      else expiry.expire(reservation);
      return null;
    } finally {
      jdbc.execute("SET timestamp=0");
    }
  }

  @Test
  @DisplayName("동시에 열 번 만료해도 자리와 TIMEOUT 이력은 한 번만 반환한다")
  void duplicateExpiry() throws Exception {
    jdbc.update("UPDATE reservation SET expires_at=NOW(6)-INTERVAL 1 SECOND");
    List<Callable<ErrorCode>> calls = new ArrayList<>();
    for (int i = 0; i < 10; i++)
      calls.add(
          () -> {
            expiry.expire(reservation);
            return null;
          });
    var results = race(calls);
    assertThat(results.stream().filter(r -> r == null).count()).isEqualTo(1);
    assertThat(results.stream().filter(r -> r == ErrorCode.INVALID_STATE).count()).isEqualTo(9);
    assertThat(jdbc.queryForObject("SELECT status FROM reservation", String.class))
        .isEqualTo("EXPIRED");
    assertThat(jdbc.queryForObject("SELECT close_reason FROM reservation", String.class))
        .isEqualTo("TIMEOUT");
    assertThat(jdbc.queryForObject("SELECT remaining FROM slot", Integer.class)).isEqualTo(1);
    assertThat(count("payment")).isZero();
    assertThat(count("status_history")).isEqualTo(1);
    assertThat(jdbc.queryForObject("SELECT reason FROM status_history", String.class))
        .isEqualTo("TIMEOUT");
    consistent();
  }

  List<ErrorCode> race(List<Callable<ErrorCode>> calls) throws Exception {
    CountDownLatch ready = new CountDownLatch(calls.size());
    CountDownLatch start = new CountDownLatch(1);
    try (var executor = Executors.newFixedThreadPool(calls.size())) {
      var futures = new ArrayList<java.util.concurrent.Future<ErrorCode>>();
      for (var call : calls)
        futures.add(
            executor.submit(
                () -> {
                  ready.countDown();
                  await(start);
                  try {
                    return call.call();
                  } catch (BusinessException e) {
                    return e.getErrorCode();
                  }
                }));
      await(ready);
      start.countDown();
      List<ErrorCode> results = new ArrayList<>();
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

  void consistent() {
    assertThat(
            jdbc.queryForList(
                "SELECT s.id, s.capacity, s.remaining, s.pending_assignment, COUNT(r.id) AS active FROM slot s LEFT JOIN reservation r ON r.slot_id = s.id AND r.status IN ('HELD','CONFIRMED') GROUP BY s.id HAVING s.capacity <> s.remaining + s.pending_assignment + COUNT(r.id)"))
        .isEmpty();
    assertThat(
            jdbc.queryForList(
                "SELECT r.user_id, s.slot_date FROM reservation r JOIN slot s ON s.id = r.slot_id WHERE r.status IN ('HELD','CONFIRMED') GROUP BY r.user_id, s.slot_date HAVING COUNT(*) > 1"))
        .isEmpty();
    assertThat(
            jdbc.queryForList(
                "SELECT w.slot_id FROM waitlist w WHERE w.status = 'OFFERED' GROUP BY w.slot_id HAVING COUNT(*) <> (SELECT COUNT(*) FROM reservation r WHERE r.slot_id = w.slot_id AND r.type = 'SUCCESSION' AND r.status = 'HELD')"))
        .isEmpty();
  }
}
