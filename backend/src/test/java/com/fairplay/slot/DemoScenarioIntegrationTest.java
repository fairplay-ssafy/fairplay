package com.fairplay.slot;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;

import com.fairplay.TestcontainersConfiguration;
import com.fairplay.global.config.ClockConfig;
import com.fairplay.waitlist.WaitlistService;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.DefaultApplicationArguments;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;

/**
 * demo 시연 시나리오. hold()가 DB NOW(6)으로 지난 슬롯을 거르므로 고정 시각을 먼 미래로 둔다. 2099-01-03은 토요일이고 01-05(월)를
 * 공휴일로 설정한다.
 */
@SpringBootTest(properties = "fairplay.demo.holidays=2099-01-05")
@ActiveProfiles("demo")
@Import({TestcontainersConfiguration.class, DemoScenarioIntegrationTest.FixedClock.class})
class DemoScenarioIntegrationTest {

  private static final LocalDate SATURDAY = LocalDate.of(2099, 1, 3);
  private static final LocalDate HOLIDAY_MONDAY = LocalDate.of(2099, 1, 5);
  private static final String NEXT_WEEKDAY = "2099-01-06";

  static class MutableClock extends Clock {
    private volatile Instant instant = at(SATURDAY);

    static Instant at(LocalDate date) {
      return date.atTime(LocalTime.of(15, 0)).atZone(ClockConfig.SEOUL).toInstant();
    }

    @Override
    public ZoneId getZone() {
      return ClockConfig.SEOUL;
    }

    @Override
    public Clock withZone(ZoneId zone) {
      return Clock.fixed(instant, zone);
    }

    @Override
    public Instant instant() {
      return instant;
    }
  }

  @TestConfiguration(proxyBeanMethods = false)
  static class FixedClock {
    @Bean
    @Primary
    MutableClock mutableClock() {
      return new MutableClock();
    }
  }

  @Autowired JdbcTemplate jdbc;
  @Autowired DemoSeeder seeder;
  @Autowired MutableClock clock;
  @MockitoSpyBean WaitlistService waitlistService;

  @BeforeEach
  void resetToSaturday() {
    clear();
    clock.instant = MutableClock.at(SATURDAY);
  }

  @Test
  @DisplayName("주말에 실행하면 공휴일을 건너뛴 다음 평일에 확정 예약·대기 3명·마감 슬롯이 생긴다")
  void createsScenarioOnNextWeekday() throws Exception {
    run();

    assertScenario(NEXT_WEEKDAY);
    assertConsistent();
  }

  @Test
  @DisplayName("공휴일에 실행해도 다음 평일에 시나리오가 생긴다")
  void createsScenarioOnHoliday() throws Exception {
    clock.instant = MutableClock.at(HOLIDAY_MONDAY);

    run();

    assertScenario(NEXT_WEEKDAY);
    assertConsistent();
  }

  @Test
  @DisplayName("다시 실행하면 예약·대기·결제·이력·슬롯이 바뀌지 않는다")
  void replayDoesNotChangeAnything() throws Exception {
    run();
    var before = snapshot();

    run();

    assertThat(snapshot()).isEqualTo(before);
  }

  @Test
  @DisplayName("시나리오 중간에 실패하면 전부 롤백되고 다음 실행에서 만들어진다")
  void failureRollsBackWholeScenario() throws Exception {
    long junho =
        jdbc.queryForObject("SELECT id FROM users WHERE email = 'junho@demo.fairplay'", Long.class);
    doThrow(new IllegalStateException("boom")).when(waitlistService).register(eq(junho), anyLong());

    assertThatThrownBy(this::run).hasMessage("boom");

    for (String table : List.of("reservation", "waitlist", "payment", "status_history", "outbox")) {
      assertThat(count("SELECT COUNT(*) FROM " + table)).as(table).isZero();
    }
    assertThat(count("SELECT COUNT(*) FROM slot WHERE remaining <> capacity")).isZero();

    org.mockito.Mockito.reset(waitlistService);
    run();
    assertScenario(NEXT_WEEKDAY);
  }

  private void run() throws Exception {
    seeder.run(new DefaultApplicationArguments());
  }

  private void clear() {
    for (String table :
        List.of("payment", "reservation", "waitlist", "status_history", "outbox", "slot")) {
      jdbc.update("DELETE FROM " + table);
    }
  }

  private void assertScenario(String date) {
    List<Map<String, Object>> reservations =
        jdbc.queryForList(
            """
            SELECT u.email, r.status, f.name, CAST(s.slot_date AS CHAR) AS slot_date,
                   p.status AS payment, p.amount, s.price, s.remaining, r.slot_id, s.space_id
            FROM reservation r JOIN users u ON u.id = r.user_id
            JOIN slot s ON s.id = r.slot_id
            JOIN space sp ON sp.id = s.space_id
            JOIN facility f ON f.id = sp.facility_id
            JOIN payment p ON p.reservation_id = r.id
            ORDER BY r.id
            """);
    assertThat(reservations)
        .extracting(row -> row.get("email"))
        .containsExactly("minsu@demo.fairplay", "haneul@demo.fairplay");
    assertThat(reservations)
        .allSatisfy(
            row -> {
              assertThat(row.get("status")).isEqualTo("CONFIRMED");
              assertThat(row.get("payment")).isEqualTo("APPROVED");
              assertThat(row.get("name")).isEqualTo("신도림테니스장");
              assertThat(row.get("slot_date")).isEqualTo(date);
              assertThat(row.get("amount")).isEqualTo(row.get("price"));
              assertThat((Integer) row.get("price")).isPositive();
              assertThat(row.get("remaining")).isEqualTo(0);
            });
    assertThat(
            jdbc.queryForList(
                """
                SELECT u.email FROM waitlist w JOIN users u ON u.id = w.user_id
                WHERE w.status = 'WAITING' AND w.slot_id = ?
                ORDER BY w.created_at, w.id
                """,
                String.class,
                reservations.getFirst().get("slot_id")))
        .containsExactly("jieun@demo.fairplay", "seoyeon@demo.fairplay", "junho@demo.fairplay");
    assertThat(count("SELECT COUNT(*) FROM waitlist")).isEqualTo(3);
    assertThat(count("SELECT COUNT(*) FROM slot WHERE capacity = 10 AND remaining = 10"))
        .isEqualTo(1);
    // 예약 2건(HELD, CONFIRMED), 결제 2건(REQUESTED, APPROVED), 대기 3건
    assertThat(count("SELECT COUNT(*) FROM status_history")).isEqualTo(11);
  }

  /** docs/erd.md 정합성 검사 쿼리 ①②③ */
  private void assertConsistent() {
    for (String sql :
        List.of(
            """
            SELECT s.id, s.capacity, s.remaining, s.pending_assignment, COUNT(r.id) AS active
            FROM slot s
            LEFT JOIN reservation r ON r.slot_id = s.id AND r.status IN ('HELD','CONFIRMED')
            GROUP BY s.id HAVING s.capacity <> s.remaining + s.pending_assignment + COUNT(r.id)
            """,
            """
            SELECT r.user_id, s.slot_date FROM reservation r JOIN slot s ON s.id = r.slot_id
            WHERE r.status IN ('HELD','CONFIRMED')
            GROUP BY r.user_id, s.slot_date HAVING COUNT(*) > 1
            """,
            """
            SELECT w.slot_id FROM waitlist w WHERE w.status = 'OFFERED' GROUP BY w.slot_id
            HAVING COUNT(*) <> (SELECT COUNT(*) FROM reservation r
              WHERE r.slot_id = w.slot_id AND r.type = 'SUCCESSION' AND r.status = 'HELD')
            """)) {
      assertThat(jdbc.queryForList(sql)).isEmpty();
    }
  }

  private Map<String, List<Map<String, Object>>> snapshot() {
    return Map.of(
        "slot", jdbc.queryForList("SELECT * FROM slot ORDER BY id"),
        "reservation", jdbc.queryForList("SELECT * FROM reservation ORDER BY id"),
        "waitlist", jdbc.queryForList("SELECT * FROM waitlist ORDER BY id"),
        "payment", jdbc.queryForList("SELECT * FROM payment ORDER BY id"),
        "history", jdbc.queryForList("SELECT * FROM status_history ORDER BY id"));
  }

  private int count(String sql) {
    return jdbc.queryForObject(sql, Integer.class);
  }
}
