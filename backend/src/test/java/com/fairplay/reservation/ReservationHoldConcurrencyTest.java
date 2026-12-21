package com.fairplay.reservation;

import static org.assertj.core.api.Assertions.assertThat;

import com.fairplay.TestcontainersConfiguration;
import com.fairplay.global.error.BusinessException;
import com.fairplay.reservation.dto.HoldResult;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.MySQLContainer;

/**
 * 임시 예약(HOLD) 동시성 테스트.
 *
 * <p>요청을 동시에 출발시키는 것만으로는 실제로 겹쳤는지 알 수 없다. 그래서 테스트가 경합하는 행을 먼저 잠그고, 모든 요청이 DB에서 잠금을
 * 기다리는 것을 확인한 뒤 잠금을 푼다. 요청마다 커넥션이 하나씩 필요하므로 풀 크기(기본 10)를 동시 요청 수보다 크게 잡는다.
 */
@SpringBootTest(properties = "spring.datasource.hikari.maximum-pool-size=30")
@Import(TestcontainersConfiguration.class)
class ReservationHoldConcurrencyTest {

  private static final long TIMEOUT_SECONDS = 30;
  private static final long POLL_MILLIS = 100;
  private static final String LOCK_SLOT = "SELECT id FROM slot WHERE id = ? FOR UPDATE";
  private static final String LOCK_USER = "SELECT id FROM users WHERE id = ? FOR UPDATE";
  private static final String CREATED = "CREATED";
  private static final String EXISTING = "EXISTING";

  @Autowired ReservationService reservationService;
  @Autowired TransactionTemplate transactionTemplate;
  @Autowired JdbcTemplate jdbcTemplate;
  @Autowired MySQLContainer<?> mysqlContainer;

  private JdbcTemplate rootJdbcTemplate;
  private Long spaceId;
  private String tomorrow;

  @BeforeEach
  void setUp() {
    // 잠금 대기 조회(performance_schema)는 일반 사용자에게 권한이 없다. Testcontainers의 root 비밀번호는 일반 사용자와 같다.
    rootJdbcTemplate =
        new JdbcTemplate(
            new DriverManagerDataSource(
                mysqlContainer.getJdbcUrl(), "root", mysqlContainer.getPassword()));
    for (String table :
        List.of("status_history", "reservation", "slot", "space", "facility", "users")) {
      jdbcTemplate.update("DELETE FROM " + table);
    }
    spaceId = insertSpace();
    tomorrow =
        jdbcTemplate.queryForObject(
            "SELECT CAST(CURDATE() + INTERVAL 1 DAY AS CHAR)", String.class);
  }

  /** docs/erd.md 정합성 검사 쿼리 ①·②는 항상 0행이어야 한다. */
  @AfterEach
  void consistencyQueriesReturnNoRows() {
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
  }

  @Test
  @DisplayName("정원 1 슬롯에 20명이 동시에 요청하면 1명만 HELD이고 19명은 SLOT_FULL이다")
  void onlyOneUserHoldsLastSeat() throws Exception {
    Long slotId = insertSlot(10, 1);
    List<HoldRequest> requests = new ArrayList<>();
    for (int i = 0; i < 20; i++) {
      requests.add(new HoldRequest(insertUser(), slotId));
    }

    Outcomes outcomes = holdConcurrently(requests, LOCK_SLOT, slotId);

    assertThat(outcomes.counts())
        .containsExactlyInAnyOrderEntriesOf(Map.of(CREATED, 1, "SLOT_FULL", 19));
    assertThat(remaining(slotId)).isZero();
    assertOnlyHeldReservation(outcomes, List.of(slotId));
  }

  @Test
  @DisplayName("같은 사용자가 같은 슬롯을 동시에 10번 요청하면 예약은 1건이고 9번은 그 예약을 돌려받는다")
  void duplicateRequestsReturnSameReservation() throws Exception {
    Long userId = insertUser();
    Long slotId = insertSlot(10, 10);
    List<HoldRequest> requests = Collections.nCopies(10, new HoldRequest(userId, slotId));

    Outcomes outcomes = holdConcurrently(requests, LOCK_USER, userId);

    assertThat(outcomes.counts())
        .containsExactlyInAnyOrderEntriesOf(Map.of(CREATED, 1, EXISTING, 9));
    assertThat(remaining(slotId)).isEqualTo(9);
    assertOnlyHeldReservation(outcomes, List.of(slotId));
  }

  @Test
  @DisplayName("같은 사용자가 같은 날 다른 슬롯 2개를 동시에 요청하면 1건만 성공하고 나머지는 DAILY_LIMIT_EXCEEDED다")
  void onlyOneSlotPerDateIsHeld() throws Exception {
    Long userId = insertUser();
    Long morningSlotId = insertSlot(10, 1);
    Long eveningSlotId = insertSlot(20, 1);

    Outcomes outcomes =
        holdConcurrently(
            List.of(new HoldRequest(userId, morningSlotId), new HoldRequest(userId, eveningSlotId)),
            LOCK_USER,
            userId);

    assertThat(outcomes.counts())
        .containsExactlyInAnyOrderEntriesOf(Map.of(CREATED, 1, "DAILY_LIMIT_EXCEEDED", 1));
    Long heldSlotId = assertOnlyHeldReservation(outcomes, List.of(morningSlotId, eveningSlotId));
    Long rejectedSlotId = heldSlotId.equals(morningSlotId) ? eveningSlotId : morningSlotId;
    assertThat(remaining(heldSlotId)).isZero();
    assertThat(remaining(rejectedSlotId)).as("실패한 슬롯의 자리").isEqualTo(1);
  }

  /**
   * 요청을 한꺼번에 출발시키고, 모두 잠금 대기에 들어간 뒤에 경합 행의 잠금을 푼다. BusinessException만 오류 코드별로 세고, 교착 같은
   * 다른 예외는 Future.get()에서 그대로 던져 테스트를 실패시킨다.
   */
  private Outcomes holdConcurrently(List<HoldRequest> requests, String lockSql, Long lockedId)
      throws Exception {
    Map<String, Integer> counts = new ConcurrentHashMap<>();
    CountDownLatch ready = new CountDownLatch(requests.size());
    CountDownLatch start = new CountDownLatch(1);
    ExecutorService executor = Executors.newFixedThreadPool(requests.size());
    List<Future<Long>> futures = new ArrayList<>();
    List<Long> reservationIds = new ArrayList<>();
    try {
      for (HoldRequest request : requests) {
        futures.add(
            executor.submit(
                () -> {
                  ready.countDown();
                  if (!start.await(TIMEOUT_SECONDS, TimeUnit.SECONDS)) {
                    throw new IllegalStateException("동시 요청 시작 대기 시간이 초과됐다");
                  }
                  return hold(request, counts);
                }));
      }
      assertThat(ready.await(TIMEOUT_SECONDS, TimeUnit.SECONDS)).isTrue();

      transactionTemplate.executeWithoutResult(
          status -> {
            jdbcTemplate.queryForObject(lockSql, Long.class, lockedId);
            start.countDown();
            awaitLockWaits(requests.size());
          });

      for (Future<Long> future : futures) {
        Long reservationId = future.get(TIMEOUT_SECONDS, TimeUnit.SECONDS);
        if (reservationId != null) {
          reservationIds.add(reservationId);
        }
      }
    } finally {
      start.countDown();
      executor.shutdownNow();
      assertThat(executor.awaitTermination(TIMEOUT_SECONDS, TimeUnit.SECONDS)).isTrue();
    }
    return new Outcomes(counts, reservationIds);
  }

  /** 예약 id를 돌려준다. 업무 오류로 거절되면 null이다. */
  private Long hold(HoldRequest request, Map<String, Integer> counts) {
    try {
      HoldResult result = reservationService.hold(request.userId(), request.slotId());
      counts.merge(result.created() ? CREATED : EXISTING, 1, Integer::sum);
      return result.reservation().reservationId();
    } catch (BusinessException e) {
      counts.merge(e.getErrorCode().name(), 1, Integer::sum);
      return null;
    }
  }

  /** 잠금을 기다리는 트랜잭션이 expected개가 될 때까지 다시 조회한다. */
  private void awaitLockWaits(int expected) {
    long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(TIMEOUT_SECONDS);
    int waiting = countLockWaits();
    while (waiting < expected && System.nanoTime() < deadline) {
      try {
        TimeUnit.MILLISECONDS.sleep(POLL_MILLIS);
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
        throw new IllegalStateException("잠금 대기 확인이 중단됐다", e);
      }
      waiting = countLockWaits();
    }
    assertThat(waiting).as("동시에 잠금을 기다리는 요청 수").isEqualTo(expected);
  }

  /** information_schema.innodb_trx는 0.1초쯤 캐시되어 앞 테스트의 대기가 보일 수 있으므로 쓰지 않는다. */
  private int countLockWaits() {
    return rootJdbcTemplate.queryForObject(
        "SELECT COUNT(DISTINCT requesting_engine_transaction_id) FROM performance_schema.data_lock_waits",
        Integer.class);
  }

  /** 슬롯들에 HELD 예약 1건과 그 이력 1행만 있고, 성공한 요청은 모두 그 예약을 받았는지 확인한다. 예약된 슬롯 id를 돌려준다. */
  private Long assertOnlyHeldReservation(Outcomes outcomes, List<Long> slotIds) {
    List<Map<String, Object>> reservations = new ArrayList<>();
    for (Long slotId : slotIds) {
      reservations.addAll(
          jdbcTemplate.queryForList(
              "SELECT id, slot_id, status FROM reservation WHERE slot_id = ?", slotId));
    }
    assertThat(reservations).hasSize(1);
    Map<String, Object> reservation = reservations.getFirst();
    Long reservationId = ((Number) reservation.get("id")).longValue();
    assertThat(reservation.get("status")).isEqualTo("HELD");
    assertThat(outcomes.reservationIds()).containsOnly(reservationId);

    List<Map<String, Object>> histories =
        jdbcTemplate.queryForList(
            "SELECT target_type, target_id, from_status, to_status FROM status_history");
    assertThat(histories).hasSize(1);
    Map<String, Object> history = histories.getFirst();
    assertThat(history.get("target_type")).isEqualTo("RESERVATION");
    assertThat(((Number) history.get("target_id")).longValue()).isEqualTo(reservationId);
    assertThat(history.get("from_status")).isNull();
    assertThat(history.get("to_status")).isEqualTo("HELD");
    return ((Number) reservation.get("slot_id")).longValue();
  }

  private Long insertSpace() {
    String key = UUID.randomUUID().toString().substring(0, 8);
    jdbcTemplate.update(
        "INSERT INTO facility (source_key, name, area_name, lat, lng, pay_type, source_updated_at) "
            + "VALUES (?, '테스트 시설', '중구', 37.5, 127.0, 'PAID', '2026-12-01')",
        key);
    jdbcTemplate.update(
        "INSERT INTO space (facility_id, name, space_no, sport, weekday_svc_id) "
            + "SELECT id, '테니스장1', 1, '테니스장', ? FROM facility WHERE source_key = ?",
        key,
        key);
    return jdbcTemplate.queryForObject(
        "SELECT id FROM space WHERE weekday_svc_id = ?", Long.class, key);
  }

  private Long insertUser() {
    String email = "hold-" + UUID.randomUUID() + "@example.com";
    jdbcTemplate.update(
        "INSERT INTO users (email, password_hash, name, terms_agreed_at) "
            + "VALUES (?, 'hash', '김민수', NOW(6))",
        email);
    return jdbcTemplate.queryForObject("SELECT id FROM users WHERE email = ?", Long.class, email);
  }

  /** 내일 hour시에 시작하는 슬롯. */
  private Long insertSlot(int hour, int capacity) {
    String startAt = "%s %02d:00:00".formatted(tomorrow, hour);
    jdbcTemplate.update(
        "INSERT INTO slot (space_id, start_at, end_at, price, capacity, remaining) "
            + "VALUES (?, ?, TIMESTAMP(?) + INTERVAL 2 HOUR, 6000, ?, ?)",
        spaceId,
        startAt,
        startAt,
        capacity,
        capacity);
    return jdbcTemplate.queryForObject(
        "SELECT id FROM slot WHERE space_id = ? AND start_at = ?", Long.class, spaceId, startAt);
  }

  private int remaining(Long slotId) {
    return jdbcTemplate.queryForObject(
        "SELECT remaining FROM slot WHERE id = ?", Integer.class, slotId);
  }

  private record HoldRequest(Long userId, Long slotId) {}

  private record Outcomes(Map<String, Integer> counts, List<Long> reservationIds) {}
}
