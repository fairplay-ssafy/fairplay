package com.fairplay.slot;

import static org.assertj.core.api.Assertions.assertThat;

import com.fairplay.TestcontainersConfiguration;
import com.fairplay.payment.DelayedPaymentService;
import com.fairplay.payment.PaymentService;
import com.fairplay.payment.domain.PaymentStatus;
import com.fairplay.payment.dto.CreatePaymentRequest;
import com.fairplay.reservation.HeldReservationInserter;
import com.fairplay.reservation.ReservationService;
import com.fairplay.waitlist.WaitlistService;
import java.math.BigDecimal;
import java.util.Map;
import java.util.UUID;
import java.util.function.Consumer;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * demo profile의 기한 값이 실제 예약·결제에 쓰이는지 확인한다. 기한은 DB NOW(6)으로 계산하므로, 한 트랜잭션 안에서 MySQL 세션 시각(SET
 * timestamp)을 옮겨 가며 확인하고 마지막에 롤백한다.
 *
 * <p>컨텍스트를 새로 띄우지 않게 {@link DemoScenarioIntegrationTest}와 같은 구성(profile, 프로퍼티, Import, SpyBean)을 쓴다.
 */
@SpringBootTest(properties = "fairplay.demo.holidays=2099-01-05")
@ActiveProfiles("demo")
@Import({TestcontainersConfiguration.class, DemoScenarioIntegrationTest.FixedClock.class})
class DemoHoldDeadlineIntegrationTest {

  private static final long MINUTE_MICROS = 60_000_000L;

  @Autowired JdbcTemplate jdbc;
  @Autowired TransactionTemplate tx;
  @Autowired ReservationService reservationService;
  @Autowired HeldReservationInserter inserter;
  @Autowired PaymentService paymentService;
  @Autowired DelayedPaymentService delayedPaymentService;

  // DemoScenarioIntegrationTest와 컨텍스트를 함께 쓰려고 같은 SpyBean을 둔다. 이 테스트에서는 쓰지 않는다
  @MockitoSpyBean WaitlistService waitlistService;

  @Test
  @DisplayName("demo에서 선착순 임시 예약의 결제 기한은 DB 시각 기준 1분 뒤다")
  void normalHoldExpiresInOneMinute() {
    inRollback(
        base -> {
          Long user = insertUser("deadline-normal@example.com");
          Long slot = insertSlot(6000);

          Long reservation = reservationService.hold(user, slot).reservation().reservationId();

          assertThat(holdMicros(reservation)).isEqualTo(MINUTE_MICROS);
        });
  }

  @Test
  @DisplayName("demo에서 승계 임시 예약의 결제·수락 기한은 DB 시각 기준 1분 뒤다")
  void successionHoldExpiresInOneMinute() {
    inRollback(
        base -> {
          Long user = insertUser("deadline-succession@example.com");
          Long slot = insertSlot(6000);
          jdbc.update(
              "INSERT INTO waitlist(user_id,slot_id,status,offered_at) VALUES (?,?,'OFFERED',NOW(6))",
              user,
              slot);
          Long waitlist =
              jdbc.queryForObject("SELECT id FROM waitlist WHERE user_id=?", Long.class, user);

          Long reservation = inserter.insertSuccession(user, slot, waitlist);

          assertThat(holdMicros(reservation)).isEqualTo(MINUTE_MICROS);
        });
  }

  @Test
  @DisplayName("demo에서 DELAY 결제는 70초 뒤 응답해 1분 기한을 넘기므로 늦은 승인으로 환불된다")
  void delayedPaymentIsRefundedAfterDeadline() {
    inRollback(
        base -> {
          Long user = insertUser("deadline-delay@example.com");
          Long slot = insertSlot(6000);
          Long reservation = reservationService.hold(user, slot).reservation().reservationId();

          Long payment =
              paymentService
                  .pay(
                      user,
                      reservation,
                      new CreatePaymentRequest("DELAY", UUID.randomUUID().toString()))
                  .paymentId();

          Map<String, Object> row =
              jdbc.queryForMap(
                  """
                  SELECT p.status,
                         TIMESTAMPDIFF(MICROSECOND, NOW(6), p.pg_respond_at) AS delay,
                         TIMESTAMPDIFF(MICROSECOND, r.expires_at, p.pg_respond_at) AS after_deadline
                  FROM payment p JOIN reservation r ON r.id = p.reservation_id WHERE p.id = ?
                  """,
                  payment);
          assertThat(row.get("status")).isEqualTo("PENDING");
          assertThat(((Number) row.get("delay")).longValue()).isEqualTo(70_000_000L);
          assertThat(((Number) row.get("after_deadline")).longValue()).isEqualTo(10_000_000L);

          // 응답 예정 시각 직전에는 처리하지 않는다
          setTimestamp(base.add(new BigDecimal("69.999999")));
          delayedPaymentService.process(payment);
          assertThat(paymentStatus(payment)).isEqualTo("PENDING");

          // 응답이 도착하면 예약 기한(1분)이 이미 지났으므로 환불한다
          setTimestamp(base.add(BigDecimal.valueOf(70)));
          delayedPaymentService.process(payment);
          assertThat(paymentStatus(payment)).isEqualTo(PaymentStatus.REFUNDED.name());
          assertThat(
                  jdbc.queryForObject(
                      "SELECT refund_reason FROM payment WHERE id=?", String.class, payment))
              .isEqualTo("LATE_APPROVAL");
          assertThat(
                  jdbc.queryForObject(
                      "SELECT status FROM reservation WHERE id=?", String.class, reservation))
              .isEqualTo("HELD");
        });
  }

  /** 세션 시각(NOW(6))을 지금으로 고정하고 본문을 실행한 뒤 롤백한다. 본문은 고정한 시각(epoch 초)을 받는다. */
  private void inRollback(Consumer<BigDecimal> body) {
    tx.executeWithoutResult(
        status -> {
          try {
            BigDecimal base =
                jdbc.queryForObject("SELECT UNIX_TIMESTAMP(NOW(6))", BigDecimal.class);
            setTimestamp(base);
            body.accept(base);
          } finally {
            jdbc.execute("SET timestamp = DEFAULT");
            status.setRollbackOnly();
          }
        });
  }

  private void setTimestamp(BigDecimal seconds) {
    jdbc.update("SET timestamp = ?", seconds);
  }

  private Long insertUser(String email) {
    jdbc.update(
        "INSERT INTO users(email,password_hash,name,terms_agreed_at) VALUES (?,'hash','시연',NOW(6))",
        email);
    return jdbc.queryForObject("SELECT id FROM users WHERE email=?", Long.class, email);
  }

  private Long insertSlot(int price) {
    jdbc.update(
        "INSERT INTO facility(source_key,name,area_name,lat,lng,pay_type,source_updated_at) VALUES ('demo-deadline','기한','기한',37.5,127,'PAID','2026-12-01')");
    jdbc.update(
        "INSERT INTO space(facility_id,name,space_no,sport,weekday_svc_id) SELECT id,'기한',1,'테니스','demo-deadline' FROM facility WHERE source_key='demo-deadline'");
    jdbc.update(
        """
        INSERT INTO slot(space_id,start_at,end_at,price,capacity,remaining)
        SELECT sp.id, NOW(6) + INTERVAL 1 DAY, NOW(6) + INTERVAL 1 DAY + INTERVAL 2 HOUR, ?, 1, 1
        FROM space sp JOIN facility f ON f.id = sp.facility_id WHERE f.source_key='demo-deadline'
        """,
        price);
    return jdbc.queryForObject("SELECT MAX(id) FROM slot", Long.class);
  }

  private long holdMicros(Long reservation) {
    return jdbc.queryForObject(
        "SELECT TIMESTAMPDIFF(MICROSECOND, created_at, expires_at) FROM reservation WHERE id=?",
        Long.class,
        reservation);
  }

  private String paymentStatus(Long payment) {
    return jdbc.queryForObject("SELECT status FROM payment WHERE id=?", String.class, payment);
  }
}
