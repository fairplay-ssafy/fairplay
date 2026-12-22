package com.fairplay.payment;

import static org.assertj.core.api.Assertions.assertThat;

import com.fairplay.TestcontainersConfiguration;
import com.fairplay.global.error.BusinessException;
import com.fairplay.global.error.ErrorCode;
import com.fairplay.payment.dto.CreatePaymentRequest;
import com.fairplay.reservation.ReservationExpiryService;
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
class DelayedPaymentConcurrencyTest {
  @Autowired ReservationExpiryService expiry;
  @Autowired PaymentService payments;
  @Autowired JdbcTemplate jdbc;
  @Autowired TransactionTemplate tx;
  @Autowired DelayedPaymentService delayed;

  @org.springframework.test.context.bean.override.mockito.MockitoSpyBean
  com.fairplay.notification.NotificationRecorder notifications;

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
        "INSERT INTO reservation(reservation_no,user_id,slot_id,type,expires_at,status) VALUES ('FP-EXPIRY-RACE',?,?,'NORMAL',NOW(6)+INTERVAL 10 MINUTE,'HELD')",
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
  @DisplayName("이전 PENDING 스냅샷을 읽은 처리기도 잠금 뒤 완료 상태를 재검증한다")
  void staleSnapshot() throws Exception {
    Long id = pending();
    CountDownLatch locked = new CountDownLatch(1), snapshot = new CountDownLatch(1);
    Callable<ErrorCode> owner =
        () ->
            tx.execute(
                s -> {
                  jdbc.queryForObject(
                      "SELECT id FROM users WHERE id=? FOR UPDATE", Long.class, user);
                  locked.countDown();
                  await(snapshot);
                  delayed.process(id);
                  return null;
                });
    Callable<ErrorCode> contender =
        () ->
            tx.execute(
                s -> {
                  await(locked);
                  assertThat(
                          jdbc.queryForObject(
                              "SELECT status FROM payment WHERE id=?", String.class, id))
                      .isEqualTo("PENDING");
                  snapshot.countDown();
                  delayed.process(id);
                  return null;
                });
    assertThat(race(List.of(owner, contender))).containsOnlyNulls();
    assertThat(jdbc.queryForObject("SELECT status FROM payment", String.class))
        .isEqualTo("APPROVED");
    assertThat(count("status_history")).isEqualTo(4);
    assertThat(count("notification")).isZero();
    consistent();
  }

  Long pending() {
    Long id =
        payments
            .pay(user, reservation, new CreatePaymentRequest("DELAY", UUID.randomUUID().toString()))
            .paymentId();
    jdbc.update("UPDATE payment SET pg_respond_at=NOW(6)-INTERVAL 1 SECOND");
    return id;
  }

  @Test
  @DisplayName("동시에 열 번 승인해도 예약과 결제 이력은 한 번만 확정한다")
  void duplicateApproval() throws Exception {
    duplicate(false, false);
  }

  @Test
  @DisplayName("동시에 열 번 늦은 승인을 처리해도 환불과 알림은 한 번이다")
  void duplicateRefund() throws Exception {
    duplicate(true, false);
  }

  @Test
  @DisplayName("승계 지연 승인을 동시에 처리해도 대기는 한 번만 배정된다")
  void successionApproval() throws Exception {
    duplicate(false, true);
  }

  void duplicate(boolean late, boolean succession) throws Exception {
    if (succession) {
      jdbc.update(
          "INSERT INTO waitlist(user_id,slot_id,status,offered_at) VALUES (?,?,'OFFERED',NOW(6))",
          user,
          slot);
      jdbc.update("UPDATE reservation SET type='SUCCESSION',waitlist_id=(SELECT id FROM waitlist)");
    }
    Long id = pending();
    if (late) jdbc.update("UPDATE reservation SET expires_at=NOW(6)-INTERVAL 1 SECOND");
    List<Callable<ErrorCode>> calls = new ArrayList<>();
    for (int i = 0; i < 10; i++)
      calls.add(
          () -> {
            delayed.process(id);
            return null;
          });
    assertThat(race(calls)).containsOnlyNulls();
    assertThat(jdbc.queryForObject("SELECT status FROM payment", String.class))
        .isEqualTo(late ? "REFUNDED" : "APPROVED");
    assertThat(count("notification")).isEqualTo(late ? 1 : 0);
    assertThat(count("status_history")).isEqualTo(late ? 3 : succession ? 5 : 4);
    if (succession)
      assertThat(jdbc.queryForObject("SELECT status FROM waitlist", String.class))
          .isEqualTo("ASSIGNED");
    if (late) expiry.expire(reservation);
    consistent();
  }

  @Test
  @DisplayName("PENDING 결제 중 동시에 새 키로 요청해도 모두 진행 중 오류다")
  void newRequests() throws Exception {
    pending();
    List<Callable<ErrorCode>> calls = new ArrayList<>();
    for (int i = 0; i < 10; i++)
      calls.add(
          () -> {
            payments.pay(
                user,
                reservation,
                new CreatePaymentRequest("APPROVE", UUID.randomUUID().toString()));
            return null;
          });
    assertThat(race(calls)).containsOnly(ErrorCode.PAYMENT_IN_PROGRESS).hasSize(10);
    assertThat(count("payment")).isEqualTo(1);
    assertThat(count("status_history")).isEqualTo(2);
    consistent();
  }

  @Test
  @DisplayName("지연 승인이 먼저 잠그면 확정하고 만료는 거절한다")
  void approvalWins() throws Exception {
    ordered(true);
  }

  @Test
  @DisplayName("만료가 먼저 잠그면 정원 반환과 늦은 승인 환불을 한 번씩 처리한다")
  void expiryWins() throws Exception {
    ordered(false);
  }

  void ordered(boolean approveFirst) throws Exception {
    Long id = pending();
    jdbc.update("UPDATE reservation SET expires_at=FROM_UNIXTIME(1800000001)");
    jdbc.update("UPDATE payment SET pg_respond_at=FROM_UNIXTIME(1799999999)");
    CountDownLatch locked = new CountDownLatch(1), contender = new CountDownLatch(1);
    Callable<ErrorCode> owner =
        () ->
            tx.execute(
                s -> {
                  jdbc.queryForObject(
                      "SELECT id FROM users WHERE id=? FOR UPDATE", Long.class, user);
                  locked.countDown();
                  await(contender);
                  return timed(id, approveFirst);
                });
    Callable<ErrorCode> other =
        () -> {
          await(locked);
          contender.countDown();
          return tx.execute(s -> timed(id, !approveFirst));
        };
    var results = race(List.of(owner, other));
    assertThat(results.getFirst()).isNull();
    assertThat(results.get(1)).isEqualTo(approveFirst ? ErrorCode.INVALID_STATE : null);
    assertThat(jdbc.queryForObject("SELECT status FROM reservation", String.class))
        .isEqualTo(approveFirst ? "CONFIRMED" : "EXPIRED");
    assertThat(jdbc.queryForObject("SELECT status FROM payment", String.class))
        .isEqualTo(approveFirst ? "APPROVED" : "REFUNDED");
    assertThat(jdbc.queryForObject("SELECT remaining FROM slot", Integer.class))
        .isEqualTo(approveFirst ? 0 : 1);
    assertThat(count("notification")).isEqualTo(approveFirst ? 0 : 1);
    assertThat(count("status_history")).isEqualTo(4);
    consistent();
  }

  ErrorCode timed(Long id, boolean approve) {
    jdbc.execute("SET timestamp=" + (approve ? "1800000000" : "1800000001"));
    try {
      if (approve) delayed.process(id);
      else expiry.expire(reservation);
      return null;
    } finally {
      jdbc.execute("SET timestamp=0");
    }
  }

  @Test
  @DisplayName("환불 알림 저장이 실패하면 환불과 이력을 모두 롤백하고 재처리한다")
  void notificationRollback() {
    Long id = pending();
    jdbc.update("UPDATE reservation SET expires_at=NOW(6)-INTERVAL 1 SECOND");
    com.fairplay.notification.NotificationRecorder recorder =
        org.springframework.test.util.AopTestUtils.getUltimateTargetObject(notifications);
    org.mockito.Mockito.doThrow(new IllegalStateException("notification failure"))
        .when(recorder)
        .recordRefunded(reservation, 6000);
    try {
      org.assertj.core.api.Assertions.assertThatThrownBy(() -> delayed.process(id))
          .isInstanceOf(RuntimeException.class);
      assertThat(jdbc.queryForObject("SELECT status FROM payment", String.class))
          .isEqualTo("PENDING");
      assertThat(jdbc.queryForObject("SELECT responded_at FROM payment", java.sql.Timestamp.class))
          .isNull();
      assertThat(count("status_history")).isEqualTo(2);
      assertThat(count("notification")).isZero();
    } finally {
      org.mockito.Mockito.reset(recorder);
    }
    delayed.process(id);
    assertThat(count("notification")).isEqualTo(1);
    assertThat(count("status_history")).isEqualTo(3);
    expiry.expire(reservation);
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
                "SELECT o.event_id FROM outbox o LEFT JOIN inbox i ON i.event_id=o.event_id WHERE i.id IS NULL AND o.created_at<NOW(6)-INTERVAL 1 MINUTE"))
        .isEmpty();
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
