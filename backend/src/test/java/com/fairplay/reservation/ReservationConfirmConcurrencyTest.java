package com.fairplay.reservation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.fairplay.TestcontainersConfiguration;
import com.fairplay.global.error.BusinessException;
import com.fairplay.reservation.dto.ReservationResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.MySQLContainer;

/**
 * 무료 승계 예약 수락(#178, {@link ReservationService#confirmFreeSuccession})의 동시성 테스트.
 *
 * <p>수락과 겹치는 만료({@link ReservationExpiryService#expire}), 같은 사용자의 포기({@link ReservationService#abandon}),
 * 같은 예약의 중복 수락, 같은 슬롯 다른 사용자의 확정 취소({@link ReservationService#cancel})를 실제 서비스로 돌린다.
 *
 * <ul>
 *   <li>기한 경계는 두 세션의 DB 시각을 {@code SET timestamp}로 기한 1초 전(수락)·정각(만료)에 고정해, 둘 다 조건을 만족하는 순간을
 *       sleep 없이 만든다 (ReservationAbandonConcurrencyTest와 같은 방법).
 *   <li>순서를 고정할 때는 users 행을 먼저 잡아 두고 상대가 잠금을 기다리는 것(performance_schema.data_lock_waits)을 본 뒤 놓는다.
 *   <li>교착은 각 스레드의 예외와 InnoDB 교착 카운터(INNODB_METRICS lock_deadlocks)로 확인한다.
 *   <li>끝날 때마다 docs/erd.md 정합성 검사 ①~⑤가 0행인지 본다.
 * </ul>
 */
@SpringBootTest(properties = "spring.datasource.hikari.maximum-pool-size=30")
@Import(TestcontainersConfiguration.class)
class ReservationConfirmConcurrencyTest {

  private static final Logger log =
      LoggerFactory.getLogger(ReservationConfirmConcurrencyTest.class);
  private static final long TIMEOUT_SECONDS = 30;
  private static final Duration TIMEOUT = Duration.ofSeconds(TIMEOUT_SECONDS);
  private static final Duration POLL = Duration.ofMillis(50);
  private static final int RACE_ROUNDS = 10;
  private static final int DUPLICATE_CALLS = 10;

  /** 수락 쪽 세션 시각. 기한(DEADLINE) 1초 전이라 수락 조건(expires_at > NOW)을 만족한다. */
  private static final long BEFORE_DEADLINE = 1_800_000_000L;

  /** 만료 쪽 세션 시각. 기한 정각이라 만료 조건(expires_at <= NOW)을 만족한다. */
  private static final long AT_DEADLINE = 1_800_000_001L;

  private static final String DEADLINE_SQL = "FROM_UNIXTIME(" + AT_DEADLINE + ")";
  private static final String IN_TEN_MINUTES_SQL = "NOW(6) + INTERVAL 10 MINUTE";

  private static final String CONFIRMED = "CONFIRMED";
  private static final String EXPIRED = "EXPIRED";
  private static final String ABANDONED = "ABANDONED";
  private static final String CANCELLED = "CANCELLED";
  private static final String INVALID_STATE = "INVALID_STATE";

  @Autowired ReservationService reservationService;
  @Autowired ReservationExpiryService reservationExpiryService;
  @Autowired TransactionTemplate transactionTemplate;
  @Autowired JdbcTemplate jdbcTemplate;
  @Autowired MySQLContainer<?> mysqlContainer;

  private JdbcTemplate rootJdbcTemplate;
  private ExecutorService executor;
  private Long spaceId;
  private int nextDay;
  private int sequence;
  private long deadlocksBefore;

  @BeforeEach
  void setUp() {
    // 잠금 대기 조회(performance_schema)는 일반 사용자에게 권한이 없다. Testcontainers의 root 비밀번호는 일반 사용자와 같다.
    rootJdbcTemplate =
        new JdbcTemplate(
            new DriverManagerDataSource(
                mysqlContainer.getJdbcUrl(), "root", mysqlContainer.getPassword()));
    deleteAll();
    spaceId = insertSpace();
    nextDay = 1;
    executor = Executors.newFixedThreadPool(DUPLICATE_CALLS);
    // 카운터가 꺼져 있으면 교착 0 확인이 늘 통과하므로 켜져 있는지 먼저 본다
    assertThat(
            rootJdbcTemplate.queryForObject(
                "SELECT STATUS FROM information_schema.INNODB_METRICS WHERE NAME = 'lock_deadlocks'",
                String.class))
        .isEqualTo("enabled");
    deadlocksBefore = deadlockCount();
  }

  @AfterEach
  void tearDown() throws InterruptedException {
    executor.shutdownNow();
    assertThat(executor.awaitTermination(TIMEOUT_SECONDS, TimeUnit.SECONDS)).isTrue();
    try {
      assertThat(deadlockCount() - deadlocksBefore).as("InnoDB 교착 수").isZero();
      assertConsistencyQueriesReturnNoRows();
    } finally {
      deleteAll();
    }
  }

  // --- 1. 수락 vs 만료 Scheduler (기한 경계) ---

  @Test
  @DisplayName(
      "기한 경계에서 수락이 먼저 잠그면 만료는 users에서 기다렸다가 INVALID_STATE이고 CONFIRMED·ASSIGNED, 이벤트·알림은 없다")
  void confirmFirstThenExpirySkips() throws Exception {
    Case c = insertFreeSuccession(DEADLINE_SQL);
    Map<String, Integer> outcomes = new ConcurrentHashMap<>();
    List<Map<String, Object>> blockedOn =
        ordered(
            c.userId(),
            () -> confirmBeforeDeadline(c, outcomes, null),
            () -> expireAtDeadline(c, outcomes));

    assertThat(tablesOf(blockedOn)).as("만료가 기다린 잠금").containsExactly("users");
    assertThat(outcomes).containsExactlyInAnyOrderEntriesOf(Map.of(CONFIRMED, 1, INVALID_STATE, 1));
    assertConfirmed(c);
  }

  @Test
  @DisplayName(
      "기한 경계에서 만료가 먼저 잠그면 수락은 users에서 기다렸다가 INVALID_STATE이고 TIMEOUT·OFFER_EXPIRED·pending +1·OfferExpired 1건이다")
  void expiryFirstThenConfirmInvalid() throws Exception {
    Case c = insertFreeSuccession(DEADLINE_SQL);
    Map<String, Integer> outcomes = new ConcurrentHashMap<>();
    List<Map<String, Object>> blockedOn =
        ordered(
            c.userId(),
            () -> expireAtDeadline(c, outcomes),
            () -> confirmBeforeDeadline(c, outcomes, null));

    assertThat(tablesOf(blockedOn)).as("수락이 기다린 잠금").containsExactly("users");
    assertThat(outcomes).containsExactlyInAnyOrderEntriesOf(Map.of(EXPIRED, 1, INVALID_STATE, 1));
    assertReleased(c, "TIMEOUT");
  }

  @Test
  @DisplayName("기한 경계에서 수락과 만료가 동시에 오면 교착 없이 정확히 한쪽만 이기고 이력·이벤트·자리 수가 이긴 쪽과 맞다")
  void confirmAndExpiryRace() throws Exception {
    Map<String, Integer> winners = new ConcurrentHashMap<>();
    for (int round = 0; round < RACE_ROUNDS; round++) {
      Case c = insertFreeSuccession(DEADLINE_SQL);
      Map<String, Integer> outcomes = new ConcurrentHashMap<>();
      List<Throwable> failures =
          race(() -> confirmBeforeDeadline(c, outcomes, null), () -> expireAtDeadline(c, outcomes));

      assertThat(failures).as("round %d 예외(교착 등)", round).isEmpty();
      if (outcomes.containsKey(CONFIRMED)) {
        assertThat(outcomes)
            .as("round %d", round)
            .containsExactlyInAnyOrderEntriesOf(Map.of(CONFIRMED, 1, INVALID_STATE, 1));
        assertConfirmed(c);
        winners.merge("confirm", 1, Integer::sum);
      } else {
        assertThat(outcomes)
            .as("round %d", round)
            .containsExactlyInAnyOrderEntriesOf(Map.of(EXPIRED, 1, INVALID_STATE, 1));
        assertReleased(c, "TIMEOUT");
        winners.merge("expiry", 1, Integer::sum);
      }
    }
    log.info("1 confirm/expiry race rounds={} winners={}", RACE_ROUNDS, winners);
  }

  // --- 2. 수락 vs 포기 (같은 사용자) ---

  @Test
  @DisplayName("수락이 먼저 잠그면 포기는 users에서 기다렸다가 INVALID_STATE이고 CONFIRMED·ASSIGNED, OfferExpired는 없다")
  void confirmFirstThenAbandonInvalid() throws Exception {
    Case c = insertFreeSuccession(IN_TEN_MINUTES_SQL);
    Map<String, Integer> outcomes = new ConcurrentHashMap<>();
    List<Map<String, Object>> blockedOn =
        ordered(c.userId(), () -> confirm(c, outcomes, null), () -> abandon(c, outcomes));

    assertThat(tablesOf(blockedOn)).as("포기가 기다린 잠금").containsExactly("users");
    assertThat(outcomes).containsExactlyInAnyOrderEntriesOf(Map.of(CONFIRMED, 1, INVALID_STATE, 1));
    assertConfirmed(c);
  }

  @Test
  @DisplayName("포기가 먼저 잠그면 수락은 users에서 기다렸다가 INVALID_STATE이고 ABANDONED·OFFER_EXPIRED·pending +1이다")
  void abandonFirstThenConfirmInvalid() throws Exception {
    Case c = insertFreeSuccession(IN_TEN_MINUTES_SQL);
    Map<String, Integer> outcomes = new ConcurrentHashMap<>();
    List<Map<String, Object>> blockedOn =
        ordered(c.userId(), () -> abandon(c, outcomes), () -> confirm(c, outcomes, null));

    assertThat(tablesOf(blockedOn)).as("수락이 기다린 잠금").containsExactly("users");
    assertThat(outcomes).containsExactlyInAnyOrderEntriesOf(Map.of(ABANDONED, 1, INVALID_STATE, 1));
    assertReleased(c, ABANDONED);
  }

  @Test
  @DisplayName("같은 사용자의 수락과 포기가 동시에 오면 교착 없이 한쪽만 성공하고 다른 쪽은 INVALID_STATE다")
  void confirmAndAbandonRace() throws Exception {
    Map<String, Integer> winners = new ConcurrentHashMap<>();
    for (int round = 0; round < RACE_ROUNDS; round++) {
      Case c = insertFreeSuccession(IN_TEN_MINUTES_SQL);
      Map<String, Integer> outcomes = new ConcurrentHashMap<>();
      List<Throwable> failures = race(() -> confirm(c, outcomes, null), () -> abandon(c, outcomes));

      assertThat(failures).as("round %d 예외(교착 등)", round).isEmpty();
      if (outcomes.containsKey(CONFIRMED)) {
        assertThat(outcomes)
            .as("round %d", round)
            .containsExactlyInAnyOrderEntriesOf(Map.of(CONFIRMED, 1, INVALID_STATE, 1));
        assertConfirmed(c);
        winners.merge("confirm", 1, Integer::sum);
      } else {
        assertThat(outcomes)
            .as("round %d", round)
            .containsExactlyInAnyOrderEntriesOf(Map.of(ABANDONED, 1, INVALID_STATE, 1));
        assertReleased(c, ABANDONED);
        winners.merge("abandon", 1, Integer::sum);
      }
    }
    log.info("2 confirm/abandon race rounds={} winners={}", RACE_ROUNDS, winners);
  }

  // --- 3. 같은 예약 수락 동시 ---

  @Test
  @DisplayName("같은 무료 승계 HELD를 동시에 열 번 수락하면 모두 200으로 같은 예약을 받고 이력은 2행, 대기 ASSIGNED는 1건이다")
  void duplicateConfirm() throws Exception {
    Case c = insertFreeSuccession(IN_TEN_MINUTES_SQL);
    Map<String, Integer> outcomes = new ConcurrentHashMap<>();
    List<ReservationResponse> responses = new CopyOnWriteArrayList<>();
    List<Runnable> calls = new ArrayList<>();
    for (int i = 0; i < DUPLICATE_CALLS; i++) {
      calls.add(() -> confirm(c, outcomes, responses));
    }
    List<Throwable> failures = raceAll(calls);
    log.info("3 duplicate confirm outcomes={}", outcomes);

    assertThat(failures).as("예외(교착 등)").isEmpty();
    assertThat(outcomes).containsExactlyInAnyOrderEntriesOf(Map.of(CONFIRMED, DUPLICATE_CALLS));
    assertThat(responses).hasSize(DUPLICATE_CALLS);
    assertThat(responses.stream().distinct().toList()).as("모두 같은 응답").hasSize(1);
    ReservationResponse response = responses.get(0);
    assertThat(response.reservationId()).isEqualTo(c.reservationId());
    assertThat(response.status().name()).isEqualTo(CONFIRMED);
    assertThat(response.amount()).isZero();
    assertThat(
            count(
                "SELECT COUNT(*) FROM waitlist WHERE slot_id = ? AND status = 'ASSIGNED'",
                c.slotId()))
        .as("ASSIGNED 대기 수")
        .isEqualTo(1);
    assertConfirmed(c);
  }

  // --- 4. 수락 vs 같은 슬롯 다른 사용자의 확정 취소 (정원 2) ---

  @Test
  @DisplayName("정원 2 슬롯에서 수락과 다른 사용자의 확정 취소가 동시에 오면 교착 없이 둘 다 성공하고 자리 수가 맞다")
  void confirmAndOtherCancelRace() throws Exception {
    for (int round = 0; round < RACE_ROUNDS; round++) {
      Case c = insertFreeSuccessionWithConfirmedOther();
      Map<String, Integer> outcomes = new ConcurrentHashMap<>();
      List<Throwable> failures =
          race(() -> confirm(c, outcomes, null), () -> cancelOther(c, outcomes));

      assertThat(failures).as("round %d 예외(교착 등)", round).isEmpty();
      assertThat(outcomes)
          .as("round %d", round)
          .containsExactlyInAnyOrderEntriesOf(Map.of(CONFIRMED, 1, CANCELLED, 1));
      assertThat(reservationStatus(c.reservationId())).isEqualTo(CONFIRMED);
      assertThat(waitlistStatus(c.waitlistId())).isEqualTo("ASSIGNED");
      assertThat(reservationStatus(c.otherReservationId())).isEqualTo(CANCELLED);
      assertThat(slotCounters(c.slotId())).as("[remaining, pending]").containsExactly(0, 1);
      assertThat(
              count(
                  "SELECT COUNT(*) FROM outbox WHERE event_type = 'ReservationCancelled' "
                      + "AND JSON_EXTRACT(payload, '$.reservationId') = ?",
                  c.otherReservationId()))
          .as("ReservationCancelled outbox")
          .isEqualTo(1);
      assertThat(offerExpiredOutboxCount(c)).as("OfferExpired outbox").isZero();
      assertThat(historiesOf(c))
          .containsExactly("RESERVATION:HELD>CONFIRMED:", "WAITLIST:OFFERED>ASSIGNED:");
      assertThat(
              count(
                  "SELECT COUNT(*) FROM status_history WHERE target_type = 'RESERVATION' "
                      + "AND target_id = ? AND from_status = 'CONFIRMED' AND to_status = 'CANCELLED'",
                  c.otherReservationId()))
          .as("취소 이력")
          .isEqualTo(1);
    }
  }

  // --- 경우별 준비 ---

  /**
   * 무료 슬롯의 승계 HELD 1건(예약자 U)과 U의 OFFERED 대기, 다음 순번 WAITING 대기(다른 사용자). 정원 4 경우에는 다른 사용자 O의 무료
   * CONFIRMED 예약(otherReservationId)이 같은 슬롯에 있다.
   */
  private record Case(
      Long slotId,
      Long userId,
      Long reservationId,
      Long waitlistId,
      Long next,
      Long otherUserId,
      Long otherReservationId) {}

  /** 정원 1, remaining 0·pending 0 (자리는 승계 HELD가 잡고 있다). */
  private Case insertFreeSuccession(String expiresAtSql) {
    int day = nextDay++;
    Long slotId = insertFreeSlot(day, 1);
    return insertSuccessionOn(slotId, expiresAtSql, null, null);
  }

  /** 정원 2, remaining 0·pending 0. 승계 HELD 1건 + 다른 사용자의 무료 CONFIRMED 1건. */
  private Case insertFreeSuccessionWithConfirmedOther() {
    int day = nextDay++;
    Long slotId = insertFreeSlot(day, 2);
    Long otherUserId = insertUser();
    jdbcTemplate.update(
        "INSERT INTO reservation (reservation_no, user_id, slot_id, type, status, confirmed_at) "
            + "VALUES (?, ?, ?, 'NORMAL', 'CONFIRMED', NOW(6) - INTERVAL 1 HOUR)",
        "FP-CFM-%06d".formatted(++sequence),
        otherUserId,
        slotId);
    Long otherReservationId = lastId("reservation");
    return insertSuccessionOn(slotId, IN_TEN_MINUTES_SQL, otherUserId, otherReservationId);
  }

  private Case insertSuccessionOn(
      Long slotId, String expiresAtSql, Long otherUserId, Long otherReservationId) {
    Long userId = insertUser();
    jdbcTemplate.update(
        "INSERT INTO waitlist (user_id, slot_id, status, offered_at, created_at) "
            + "VALUES (?, ?, 'OFFERED', NOW(6) - INTERVAL 1 MINUTE, NOW(6) - INTERVAL 60 SECOND)",
        userId,
        slotId);
    Long waitlistId = lastId("waitlist");
    jdbcTemplate.update(
        "INSERT INTO reservation (reservation_no, user_id, slot_id, type, waitlist_id, expires_at, status) "
            + "VALUES (?, ?, ?, 'SUCCESSION', ?, %s, 'HELD')".formatted(expiresAtSql),
        "FP-CFM-%06d".formatted(++sequence),
        userId,
        slotId,
        waitlistId);
    Long reservationId = lastId("reservation");
    Long nextUserId = insertUser();
    jdbcTemplate.update(
        "INSERT INTO waitlist (user_id, slot_id, status, created_at) "
            + "VALUES (?, ?, 'WAITING', NOW(6) - INTERVAL 20 SECOND)",
        nextUserId,
        slotId);
    Long next = lastId("waitlist");
    return new Case(
        slotId, userId, reservationId, waitlistId, next, otherUserId, otherReservationId);
  }

  // --- 실행 ---

  private void confirm(Case c, Map<String, Integer> outcomes, List<ReservationResponse> responses) {
    recordOutcome(
        outcomes,
        CONFIRMED,
        () -> {
          ReservationResponse response =
              reservationService.confirmFreeSuccession(c.userId(), c.reservationId());
          if (responses != null) {
            responses.add(response);
          }
        });
  }

  private void confirmBeforeDeadline(
      Case c, Map<String, Integer> outcomes, List<ReservationResponse> responses) {
    recordOutcome(
        outcomes,
        CONFIRMED,
        () ->
            atTimestamp(
                BEFORE_DEADLINE,
                () -> {
                  ReservationResponse response =
                      reservationService.confirmFreeSuccession(c.userId(), c.reservationId());
                  if (responses != null) {
                    responses.add(response);
                  }
                }));
  }

  private void expireAtDeadline(Case c, Map<String, Integer> outcomes) {
    recordOutcome(
        outcomes,
        EXPIRED,
        () -> atTimestamp(AT_DEADLINE, () -> reservationExpiryService.expire(c.reservationId())));
  }

  private void abandon(Case c, Map<String, Integer> outcomes) {
    recordOutcome(
        outcomes, ABANDONED, () -> reservationService.abandon(c.userId(), c.reservationId()));
  }

  private void cancelOther(Case c, Map<String, Integer> outcomes) {
    recordOutcome(
        outcomes,
        CANCELLED,
        () -> reservationService.cancel(c.otherUserId(), c.otherReservationId()));
  }

  /** 성공이면 okLabel, 업무 오류면 오류 코드로 센다. 그 밖의 예외(교착 등)는 그대로 던진다. */
  private static void recordOutcome(Map<String, Integer> outcomes, String okLabel, Runnable work) {
    try {
      work.run();
      outcomes.merge(okLabel, 1, Integer::sum);
    } catch (BusinessException e) {
      outcomes.merge(e.getErrorCode().name(), 1, Integer::sum);
    }
  }

  /**
   * 이 세션의 DB 시각(NOW(6))을 고정하고 work를 한 트랜잭션에서 실행한다. 바깥 트랜잭션이 있으면 합류해 같은 커넥션을 쓴다. 업무 오류는
   * 트랜잭션을 롤백한 뒤 그대로 던진다.
   */
  private void atTimestamp(long epochSeconds, Runnable work) {
    transactionTemplate.executeWithoutResult(
        status -> {
          jdbcTemplate.execute("SET timestamp = " + epochSeconds);
          try {
            work.run();
          } finally {
            jdbcTemplate.execute("SET timestamp = 0");
          }
        });
  }

  /**
   * first를 먼저 잠금을 쥔 쪽으로, second를 그 잠금을 기다리는 쪽으로 순서를 고정한다. 바깥 트랜잭션이 lockUserId의 users 행을 잡은 채
   * second가 잠금을 기다리는 것을 본 뒤 first를 실행하고 커밋한다. second가 기다린 잠금을 돌려준다.
   *
   * <p>first가 업무 오류로 끝나면(합류한 트랜잭션이 롤백 전용) 바뀐 것이 없으므로 바깥 트랜잭션을 조용히 롤백해 users 잠금을 놓는다.
   */
  private List<Map<String, Object>> ordered(Long lockUserId, Runnable first, Runnable second)
      throws Exception {
    CountDownLatch locked = new CountDownLatch(1);
    CountDownLatch secondBlocked = new CountDownLatch(1);
    List<Future<?>> futures = new ArrayList<>();
    List<Map<String, Object>> blockedOn = new ArrayList<>();
    try {
      futures.add(
          executor.submit(
              () ->
                  transactionTemplate.executeWithoutResult(
                      status -> {
                        lockUser(lockUserId);
                        locked.countDown();
                        awaitLatch(secondBlocked);
                        first.run();
                        if (status.isRollbackOnly()) {
                          status.setRollbackOnly();
                        }
                      })));
      awaitLatch(locked);
      futures.add(executor.submit(second));
      awaitLockWaits(1);
      blockedOn.addAll(lockWaitDetails());
      secondBlocked.countDown();
    } finally {
      locked.countDown();
      secondBlocked.countDown();
    }
    List<Throwable> failures = failuresOf(futures);
    log.info("ordered blockedOn={} failures={}", blockedOn, failures);
    assertThat(failures).as("예외(교착 등)").isEmpty();
    return blockedOn;
  }

  private List<Throwable> race(Runnable left, Runnable right) throws Exception {
    return raceAll(List.of(left, right));
  }

  /** 작업을 모두 준비시킨 뒤 한 번에 출발시키고, 업무 오류가 아닌 예외를 모아 돌려준다. */
  private List<Throwable> raceAll(List<Runnable> works) throws Exception {
    CountDownLatch ready = new CountDownLatch(works.size());
    CountDownLatch start = new CountDownLatch(1);
    List<Future<?>> futures = new ArrayList<>();
    try {
      for (Runnable work : works) {
        futures.add(executor.submit(startTogether(ready, start, work)));
      }
      assertThat(ready.await(TIMEOUT_SECONDS, TimeUnit.SECONDS)).isTrue();
      start.countDown();
    } finally {
      start.countDown();
    }
    return failuresOf(futures);
  }

  private static Callable<Void> startTogether(
      CountDownLatch ready, CountDownLatch start, Runnable work) {
    return () -> {
      ready.countDown();
      awaitLatch(start);
      work.run();
      return null;
    };
  }

  /** 모든 작업이 끝나기를 기다려, 업무 오류가 아닌 예외(교착 등)로 끝난 것의 원인을 돌려준다. */
  private static List<Throwable> failuresOf(List<Future<?>> futures) throws Exception {
    List<Throwable> failures = new ArrayList<>();
    for (Future<?> future : futures) {
      try {
        future.get(TIMEOUT_SECONDS, TimeUnit.SECONDS);
      } catch (ExecutionException e) {
        failures.add(e.getCause());
      }
    }
    return failures;
  }

  private static void awaitLatch(CountDownLatch latch) {
    try {
      if (!latch.await(TIMEOUT_SECONDS, TimeUnit.SECONDS)) {
        throw new IllegalStateException("latch 대기 시간이 초과됐다");
      }
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new IllegalStateException("latch 대기가 중단됐다", e);
    }
  }

  private void lockUser(Long userId) {
    jdbcTemplate.queryForObject("SELECT id FROM users WHERE id = ? FOR UPDATE", Long.class, userId);
  }

  // --- 잠금 관찰 ---

  /** 잠금을 기다리는 트랜잭션이 expected개가 될 때까지 짧은 간격으로 다시 조회한다. */
  private void awaitLockWaits(int expected) {
    await().atMost(TIMEOUT).pollInterval(POLL).until(() -> countLockWaits() >= expected);
    assertThat(countLockWaits()).as("동시에 잠금을 기다리는 트랜잭션 수").isEqualTo(expected);
  }

  private int countLockWaits() {
    return rootJdbcTemplate.queryForObject(
        "SELECT COUNT(DISTINCT requesting_engine_transaction_id) FROM performance_schema.data_lock_waits",
        Integer.class);
  }

  /** 기다리는 잠금 요청마다 테이블·인덱스·잠금 종류 1행. */
  private List<Map<String, Object>> lockWaitDetails() {
    return rootJdbcTemplate.queryForList(
        "SELECT l.OBJECT_NAME, l.INDEX_NAME, l.LOCK_TYPE, l.LOCK_MODE, l.LOCK_DATA "
            + "FROM performance_schema.data_locks l "
            + "WHERE l.ENGINE_LOCK_ID IN "
            + "(SELECT REQUESTING_ENGINE_LOCK_ID FROM performance_schema.data_lock_waits)");
  }

  private static List<String> tablesOf(List<Map<String, Object>> locks) {
    return locks.stream().map(row -> (String) row.get("OBJECT_NAME")).toList();
  }

  /** 서버가 시작한 뒤 InnoDB가 찾아 끊은 교착 수. */
  private long deadlockCount() {
    return rootJdbcTemplate.queryForObject(
        "SELECT COUNT FROM information_schema.INNODB_METRICS WHERE NAME = 'lock_deadlocks'",
        Long.class);
  }

  // --- 확인 ---

  /** 수락이 이겼다. 예약 CONFIRMED(confirmed_at 있음)·대기 ASSIGNED, 이력 2행, 자리·결제·이벤트·알림은 그대로다. */
  private void assertConfirmed(Case c) {
    assertThat(
            jdbcTemplate.queryForObject(
                "SELECT CONCAT(status, ':', confirmed_at IS NOT NULL, ':', COALESCE(close_reason, '')) "
                    + "FROM reservation WHERE id = ?",
                String.class,
                c.reservationId()))
        .isEqualTo("CONFIRMED:1:");
    assertThat(waitlistStatus(c.waitlistId())).isEqualTo("ASSIGNED");
    assertThat(waitlistStatus(c.next())).as("다음 순번은 그대로").isEqualTo("WAITING");
    assertThat(slotCounters(c.slotId())).as("[remaining, pending]").containsExactly(0, 0);
    assertThat(historiesOf(c))
        .containsExactly("RESERVATION:HELD>CONFIRMED:", "WAITLIST:OFFERED>ASSIGNED:");
    assertThat(
            count(
                "SELECT COUNT(*) FROM outbox WHERE JSON_EXTRACT(payload, '$.reservationId') = ?",
                c.reservationId()))
        .as("이 예약의 outbox")
        .isZero();
    assertThat(count("SELECT COUNT(*) FROM payment WHERE reservation_id = ?", c.reservationId()))
        .as("payment")
        .isZero();
    assertThat(notificationTypesOf(c.userId())).as("알림").isEmpty();
  }

  /**
   * 만료(TIMEOUT)나 포기(ABANDONED) 한쪽만 HELD → EXPIRED로 바꿨다. 대기 OFFER_EXPIRED·pending +1·OfferExpired 1건,
   * 이력은 같은 eventId로 2행이다. 알림은 만료(TIMEOUT)일 때만 OFFER_EXPIRED 1건이다.
   */
  private void assertReleased(Case c, String reason) {
    assertThat(
            jdbcTemplate.queryForObject(
                "SELECT CONCAT(status, ':', close_reason, ':', confirmed_at IS NULL) "
                    + "FROM reservation WHERE id = ?",
                String.class,
                c.reservationId()))
        .isEqualTo("EXPIRED:" + reason + ":1");
    assertThat(waitlistStatus(c.waitlistId())).isEqualTo("OFFER_EXPIRED");
    assertThat(waitlistStatus(c.next())).as("다음 순번은 이벤트 처리 전이다").isEqualTo("WAITING");
    assertThat(slotCounters(c.slotId())).as("[remaining, pending]").containsExactly(0, 1);
    assertThat(offerExpiredOutboxCount(c)).as("OfferExpired outbox").isEqualTo(1);
    String eventId =
        jdbcTemplate.queryForObject(
            "SELECT event_id FROM outbox WHERE event_type = 'OfferExpired' "
                + "AND JSON_EXTRACT(payload, '$.reservationId') = ?",
            String.class,
            c.reservationId());
    assertThat(historiesOf(c))
        .containsExactly(
            "RESERVATION:HELD>EXPIRED:" + reason, "WAITLIST:OFFERED>OFFER_EXPIRED:" + reason);
    assertThat(
            count(
                "SELECT COUNT(*) FROM status_history WHERE event_id = ? AND target_id IN (?, ?)",
                eventId,
                c.reservationId(),
                c.waitlistId()))
        .as("이력 2행의 event_id = OfferExpired eventId")
        .isEqualTo(2);
    assertThat(notificationTypesOf(c.userId()))
        .as("알림(포기는 없음, 만료는 OFFER_EXPIRED)")
        .isEqualTo(reason.equals("TIMEOUT") ? List.of("OFFER_EXPIRED") : List.of());
  }

  /** docs/erd.md 정합성 검사 쿼리 ①~⑤ (원문 그대로). */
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
                """
                SELECT o.event_id FROM outbox o LEFT JOIN inbox i ON i.event_id = o.event_id
                WHERE i.id IS NULL AND o.created_at < NOW(6) - INTERVAL 1 MINUTE
                """))
        .as("④ 처리되지 않은 이벤트")
        .isEmpty();
    assertThat(
            jdbcTemplate.queryForList(
                """
                SELECT id FROM reservation WHERE status = 'HELD' AND expires_at < NOW(6) - INTERVAL 1 MINUTE
                """))
        .as("⑤ 만료 처리 멈춤")
        .isEmpty();
  }

  // --- 조회 ---

  /** 이 경우의 예약·대기 이력 "대상:from>to:reason"을 남긴 순서대로. from·reason이 없으면 빈 문자열이다. */
  private List<String> historiesOf(Case c) {
    return jdbcTemplate.queryForList(
        "SELECT CONCAT(target_type, ':', COALESCE(from_status, ''), '>', to_status, ':', "
            + "COALESCE(reason, '')) FROM status_history "
            + "WHERE (target_type = 'RESERVATION' AND target_id = ?) "
            + "OR (target_type = 'WAITLIST' AND target_id IN (?, ?)) ORDER BY id",
        String.class,
        c.reservationId(),
        c.waitlistId(),
        c.next());
  }

  private List<String> notificationTypesOf(Long userId) {
    return jdbcTemplate.queryForList(
        "SELECT type FROM notification WHERE user_id = ? ORDER BY id", String.class, userId);
  }

  private String reservationStatus(Long reservationId) {
    return jdbcTemplate.queryForObject(
        "SELECT status FROM reservation WHERE id = ?", String.class, reservationId);
  }

  private String waitlistStatus(Long waitlistId) {
    return jdbcTemplate.queryForObject(
        "SELECT status FROM waitlist WHERE id = ?", String.class, waitlistId);
  }

  private int offerExpiredOutboxCount(Case c) {
    return count(
        "SELECT COUNT(*) FROM outbox WHERE event_type = 'OfferExpired' "
            + "AND JSON_EXTRACT(payload, '$.reservationId') = ?",
        c.reservationId());
  }

  /** [remaining, pending_assignment] */
  private List<Integer> slotCounters(Long slotId) {
    return jdbcTemplate.queryForObject(
        "SELECT remaining, pending_assignment FROM slot WHERE id = ?",
        (rs, rowNum) -> List.of(rs.getInt(1), rs.getInt(2)),
        slotId);
  }

  private int count(String sql, Object... args) {
    return jdbcTemplate.queryForObject(sql, Integer.class, args);
  }

  // --- 준비 ---

  private void deleteAll() {
    for (String table :
        List.of(
            "inbox",
            "outbox",
            "notification",
            "status_history",
            "payment",
            "reservation",
            "waitlist",
            "favorite",
            "slot",
            "space",
            "facility",
            "users")) {
      jdbcTemplate.update("DELETE FROM " + table);
    }
  }

  private Long insertSpace() {
    String key = "confirm-cc-" + UUID.randomUUID().toString().substring(0, 8);
    jdbcTemplate.update(
        "INSERT INTO facility (source_key, name, area_name, lat, lng, pay_type, source_updated_at) "
            + "VALUES (?, '응봉공원 테니스장', '성동구', 37.5, 127.0, 'FREE', '2026-12-01')",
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
    String email = "confirm-cc-" + UUID.randomUUID() + "@example.com";
    jdbcTemplate.update(
        "INSERT INTO users (email, password_hash, name, terms_agreed_at) "
            + "VALUES (?, 'hash', '김민수', NOW(6))",
        email);
    return jdbcTemplate.queryForObject("SELECT id FROM users WHERE email = ?", Long.class, email);
  }

  /** day일 뒤 10시에 시작하는 무료 슬롯. 모든 자리는 진행 중 예약이 잡고 있어 remaining 0·pending 0이다. */
  private Long insertFreeSlot(int day, int capacity) {
    String startAt = "TIMESTAMP(CURDATE()) + INTERVAL %d DAY + INTERVAL 10 HOUR".formatted(day);
    jdbcTemplate.update(
        "INSERT INTO slot (space_id, start_at, end_at, price, capacity, remaining, pending_assignment) "
            + "VALUES (?, %1$s, %1$s + INTERVAL 2 HOUR, 0, ?, 0, 0)".formatted(startAt),
        spaceId,
        capacity);
    return lastId("slot");
  }

  private Long lastId(String table) {
    return jdbcTemplate.queryForObject("SELECT MAX(id) FROM " + table, Long.class);
  }
}
