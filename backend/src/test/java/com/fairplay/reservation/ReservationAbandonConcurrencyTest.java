package com.fairplay.reservation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.fairplay.TestcontainersConfiguration;
import com.fairplay.global.error.BusinessException;
import com.fairplay.payment.DelayedPaymentService;
import com.fairplay.payment.PaymentService;
import com.fairplay.payment.dto.CreatePaymentRequest;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.ConcurrentHashMap;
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
 * 임시 예약·배정 포기(#45, {@link ReservationService#abandon})의 동시성 테스트.
 *
 * <p>포기와 겹치는 만료({@link ReservationExpiryService#expire}), 결제 승인·지연 결제 요청({@link PaymentService#pay}), 지연
 * 결제 처리({@link DelayedPaymentService#process}), 같은 사용자의 다른 슬롯 임시 예약({@link ReservationService#hold})을 실제
 * 서비스로 돌린다. 승계 포기 뒤 다음 순번 배정과 같은 슬롯의 Consumer 배정·대기 등록은 event 패키지의
 * SuccessionAbandonConcurrencyTest가 본다.
 *
 * <ul>
 *   <li>기한 경계는 두 세션의 DB 시각을 {@code SET timestamp}로 기한 1초 전(포기)·정각(만료)에 고정해, 둘 다 조건을 만족하는 순간을
 *       sleep 없이 만든다 (SuccessionExpiryConcurrencyTest와 같은 방법).
 *   <li>순서를 고정할 때는 users 행을 먼저 잡아 두고 상대가 잠금을 기다리는 것(performance_schema.data_lock_waits)을 본 뒤 놓는다.
 *   <li>교착은 각 스레드의 예외와 InnoDB 교착 카운터(INNODB_METRICS lock_deadlocks)로 확인한다.
 *   <li>끝날 때마다 docs/erd.md 정합성 검사 ①~④가 0행인지 본다.
 * </ul>
 */
@SpringBootTest(properties = "spring.datasource.hikari.maximum-pool-size=30")
@Import(TestcontainersConfiguration.class)
class ReservationAbandonConcurrencyTest {

  private static final Logger log =
      LoggerFactory.getLogger(ReservationAbandonConcurrencyTest.class);
  private static final long TIMEOUT_SECONDS = 30;
  private static final Duration TIMEOUT = Duration.ofSeconds(TIMEOUT_SECONDS);
  private static final Duration POLL = Duration.ofMillis(50);
  private static final int RACE_ROUNDS = 10;
  private static final int DUPLICATE_CALLS = 10;

  /** 포기·결제 쪽 세션 시각. 기한(DEADLINE) 1초 전이라 포기 조건(expires_at > NOW)을 만족한다. */
  private static final long BEFORE_DEADLINE = 1_800_000_000L;

  /** 만료 쪽 세션 시각. 기한 정각이라 만료 조건(expires_at <= NOW)을 만족한다. */
  private static final long AT_DEADLINE = 1_800_000_001L;

  private static final String DEADLINE_SQL = "FROM_UNIXTIME(" + AT_DEADLINE + ")";
  private static final String IN_TEN_MINUTES_SQL = "NOW(6) + INTERVAL 10 MINUTE";

  private static final String ABANDONED = "ABANDONED";
  private static final String EXPIRED = "EXPIRED";
  private static final String PAID = "PAID";
  private static final String DELAY_REQUESTED = "DELAY_REQUESTED";
  private static final String DELAYED_DONE = "DELAYED_DONE";
  private static final String HELD = "HELD";
  private static final String INVALID_STATE = "INVALID_STATE";
  private static final String PAYMENT_IN_PROGRESS = "PAYMENT_IN_PROGRESS";
  private static final String DAILY_LIMIT_EXCEEDED = "DAILY_LIMIT_EXCEEDED";

  @Autowired ReservationService reservationService;
  @Autowired ReservationExpiryService reservationExpiryService;
  @Autowired PaymentService paymentService;
  @Autowired DelayedPaymentService delayedPaymentService;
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

  // --- 1. 포기 vs 만료 Scheduler (기한 경계) ---

  @Test
  @DisplayName("기한 경계에서 일반 HELD 포기가 먼저 잠그면 만료는 users에서 기다렸다가 INVALID_STATE이고 ABANDONED·자리 +1 한 번이다")
  void normalAbandonFirstThenExpirySkips() throws Exception {
    Case c = insertNormal(DEADLINE_SQL);
    Map<String, Integer> outcomes = new ConcurrentHashMap<>();
    List<Map<String, Object>> blockedOn =
        ordered(
            c.userId(),
            () -> abandonBeforeDeadline(c, outcomes),
            () -> expireAtDeadline(c, outcomes));

    assertThat(tablesOf(blockedOn)).as("만료가 기다린 잠금").containsExactly("users");
    assertThat(outcomes).containsExactlyInAnyOrderEntriesOf(Map.of(ABANDONED, 1, INVALID_STATE, 1));
    assertReleased(c, ABANDONED);
  }

  @Test
  @DisplayName("기한 경계에서 일반 HELD 만료가 먼저 잠그면 포기는 users에서 기다렸다가 INVALID_STATE이고 TIMEOUT·자리 +1 한 번이다")
  void normalExpiryFirstThenAbandonInvalid() throws Exception {
    Case c = insertNormal(DEADLINE_SQL);
    Map<String, Integer> outcomes = new ConcurrentHashMap<>();
    List<Map<String, Object>> blockedOn =
        ordered(
            c.userId(),
            () -> expireAtDeadline(c, outcomes),
            () -> abandonBeforeDeadline(c, outcomes));

    assertThat(tablesOf(blockedOn)).as("포기가 기다린 잠금").containsExactly("users");
    assertThat(outcomes).containsExactlyInAnyOrderEntriesOf(Map.of(EXPIRED, 1, INVALID_STATE, 1));
    assertReleased(c, "TIMEOUT");
  }

  @Test
  @DisplayName("기한 경계에서 일반 HELD 포기와 만료가 동시에 오면 교착 없이 한쪽만 EXPIRED로 바꾸고 자리는 1번만 돌아온다")
  void normalAbandonAndExpiryRace() throws Exception {
    raceAbandonAndExpiry(false);
  }

  @Test
  @DisplayName(
      "기한 경계에서 승계 HELD 포기가 먼저 잠그면 만료는 INVALID_STATE이고 OFFER_EXPIRED·pending +1·OfferExpired 1건, 알림은 없다")
  void successionAbandonFirstThenExpirySkips() throws Exception {
    Case c = insertSuccession(DEADLINE_SQL);
    Map<String, Integer> outcomes = new ConcurrentHashMap<>();
    List<Map<String, Object>> blockedOn =
        ordered(
            c.userId(),
            () -> abandonBeforeDeadline(c, outcomes),
            () -> expireAtDeadline(c, outcomes));

    assertThat(tablesOf(blockedOn)).as("만료가 기다린 잠금").containsExactly("users");
    assertThat(outcomes).containsExactlyInAnyOrderEntriesOf(Map.of(ABANDONED, 1, INVALID_STATE, 1));
    assertReleased(c, ABANDONED);
  }

  @Test
  @DisplayName(
      "기한 경계에서 승계 HELD 만료가 먼저 잠그면 포기는 INVALID_STATE이고 TIMEOUT·OfferExpired 1건, OFFER_EXPIRED 알림 1건이다")
  void successionExpiryFirstThenAbandonInvalid() throws Exception {
    Case c = insertSuccession(DEADLINE_SQL);
    Map<String, Integer> outcomes = new ConcurrentHashMap<>();
    List<Map<String, Object>> blockedOn =
        ordered(
            c.userId(),
            () -> expireAtDeadline(c, outcomes),
            () -> abandonBeforeDeadline(c, outcomes));

    assertThat(tablesOf(blockedOn)).as("포기가 기다린 잠금").containsExactly("users");
    assertThat(outcomes).containsExactlyInAnyOrderEntriesOf(Map.of(EXPIRED, 1, INVALID_STATE, 1));
    assertReleased(c, "TIMEOUT");
  }

  @Test
  @DisplayName(
      "기한 경계에서 승계 HELD 포기와 만료가 동시에 오면 교착 없이 한쪽만 이기고 pending·OfferExpired는 1번, 알림은 TIMEOUT일 때만이다")
  void successionAbandonAndExpiryRace() throws Exception {
    raceAbandonAndExpiry(true);
  }

  private void raceAbandonAndExpiry(boolean succession) throws Exception {
    Map<String, Integer> winners = new ConcurrentHashMap<>();
    for (int round = 0; round < RACE_ROUNDS; round++) {
      Case c = succession ? insertSuccession(DEADLINE_SQL) : insertNormal(DEADLINE_SQL);
      Map<String, Integer> outcomes = new ConcurrentHashMap<>();
      List<Throwable> failures =
          race(() -> abandonBeforeDeadline(c, outcomes), () -> expireAtDeadline(c, outcomes));

      assertThat(failures).as("round %d 예외(교착 등)", round).isEmpty();
      if (outcomes.containsKey(ABANDONED)) {
        assertThat(outcomes)
            .as("round %d", round)
            .containsExactlyInAnyOrderEntriesOf(Map.of(ABANDONED, 1, INVALID_STATE, 1));
        assertReleased(c, ABANDONED);
        winners.merge("abandon", 1, Integer::sum);
      } else {
        assertThat(outcomes)
            .as("round %d", round)
            .containsExactlyInAnyOrderEntriesOf(Map.of(EXPIRED, 1, INVALID_STATE, 1));
        assertReleased(c, "TIMEOUT");
        winners.merge("expiry", 1, Integer::sum);
      }
    }
    log.info(
        "1 abandon/expiry race succession={} rounds={} winners={}",
        succession,
        RACE_ROUNDS,
        winners);
  }

  // --- 2. 같은 예약 포기 동시 ---

  @Test
  @DisplayName("같은 일반 HELD를 동시에 열 번 포기하면 1번만 성공하고 나머지는 INVALID_STATE, 자리·이력은 한 번만 바뀐다")
  void duplicateNormalAbandon() throws Exception {
    duplicateAbandon(insertNormal(IN_TEN_MINUTES_SQL));
  }

  @Test
  @DisplayName("같은 승계 HELD를 동시에 열 번 포기하면 1번만 성공하고 pending +1·OfferExpired·이력은 한 번이다")
  void duplicateSuccessionAbandon() throws Exception {
    duplicateAbandon(insertSuccession(IN_TEN_MINUTES_SQL));
  }

  private void duplicateAbandon(Case c) throws Exception {
    Map<String, Integer> outcomes = new ConcurrentHashMap<>();
    List<Runnable> calls = new ArrayList<>();
    for (int i = 0; i < DUPLICATE_CALLS; i++) {
      calls.add(() -> abandon(c, outcomes));
    }
    List<Throwable> failures = raceAll(calls);
    log.info("2 duplicate abandon succession={} outcomes={}", c.succession(), outcomes);

    assertThat(failures).as("예외(교착 등)").isEmpty();
    assertThat(outcomes)
        .containsExactlyInAnyOrderEntriesOf(
            Map.of(ABANDONED, 1, INVALID_STATE, DUPLICATE_CALLS - 1));
    assertReleased(c, ABANDONED);
  }

  // --- 3. 포기 vs 결제 승인 ---

  @Test
  @DisplayName("결제 승인이 먼저 잠그면 포기는 users에서 기다렸다가 INVALID_STATE이고 CONFIRMED, 자리는 돌아오지 않는다")
  void approvalFirstThenAbandonInvalid() throws Exception {
    Case c = insertNormal(IN_TEN_MINUTES_SQL);
    Map<String, Integer> outcomes = new ConcurrentHashMap<>();
    List<Map<String, Object>> blockedOn =
        ordered(c.userId(), () -> approve(c, outcomes), () -> abandon(c, outcomes));

    assertThat(tablesOf(blockedOn)).as("포기가 기다린 잠금").containsExactly("users");
    assertThat(outcomes).containsExactlyInAnyOrderEntriesOf(Map.of(PAID, 1, INVALID_STATE, 1));
    assertApprovedByPay(c);
  }

  @Test
  @DisplayName("포기가 먼저 잠그면 결제 승인은 users에서 기다렸다가 INVALID_STATE이고 결제 행은 남지 않는다")
  void abandonFirstThenApprovalInvalid() throws Exception {
    Case c = insertNormal(IN_TEN_MINUTES_SQL);
    Map<String, Integer> outcomes = new ConcurrentHashMap<>();
    List<Map<String, Object>> blockedOn =
        ordered(c.userId(), () -> abandon(c, outcomes), () -> approve(c, outcomes));

    assertThat(tablesOf(blockedOn)).as("결제가 기다린 잠금").containsExactly("users");
    assertThat(outcomes).containsExactlyInAnyOrderEntriesOf(Map.of(ABANDONED, 1, INVALID_STATE, 1));
    assertReleased(c, ABANDONED);
    assertThat(paymentStatuses(c)).as("롤백된 결제 시도").isEmpty();
  }

  @Test
  @DisplayName("승계 결제 승인이 먼저 잠그면 포기는 INVALID_STATE이고 CONFIRMED·ASSIGNED, OfferExpired는 없다")
  void successionApprovalFirstThenAbandonInvalid() throws Exception {
    Case c = insertSuccession(IN_TEN_MINUTES_SQL);
    Map<String, Integer> outcomes = new ConcurrentHashMap<>();
    List<Map<String, Object>> blockedOn =
        ordered(c.userId(), () -> approve(c, outcomes), () -> abandon(c, outcomes));

    assertThat(tablesOf(blockedOn)).as("포기가 기다린 잠금").containsExactly("users");
    assertThat(outcomes).containsExactlyInAnyOrderEntriesOf(Map.of(PAID, 1, INVALID_STATE, 1));
    assertApprovedByPay(c);
  }

  @Test
  @DisplayName("승계 포기가 먼저 잠그면 결제 승인은 INVALID_STATE이고 OFFER_EXPIRED·pending +1, 결제 행은 남지 않는다")
  void successionAbandonFirstThenApprovalInvalid() throws Exception {
    Case c = insertSuccession(IN_TEN_MINUTES_SQL);
    Map<String, Integer> outcomes = new ConcurrentHashMap<>();
    List<Map<String, Object>> blockedOn =
        ordered(c.userId(), () -> abandon(c, outcomes), () -> approve(c, outcomes));

    assertThat(tablesOf(blockedOn)).as("결제가 기다린 잠금").containsExactly("users");
    assertThat(outcomes).containsExactlyInAnyOrderEntriesOf(Map.of(ABANDONED, 1, INVALID_STATE, 1));
    assertReleased(c, ABANDONED);
    assertThat(paymentStatuses(c)).as("롤백된 결제 시도").isEmpty();
  }

  @Test
  @DisplayName("일반 HELD 포기와 결제 승인이 동시에 오면 교착 없이 한쪽만 성공한다")
  void normalAbandonAndApprovalRace() throws Exception {
    raceAbandonAndApproval(false);
  }

  @Test
  @DisplayName("승계 HELD 포기와 결제 승인이 동시에 오면 교착 없이 CONFIRMED·ASSIGNED이거나 OFFER_EXPIRED 중 하나다")
  void successionAbandonAndApprovalRace() throws Exception {
    raceAbandonAndApproval(true);
  }

  private void raceAbandonAndApproval(boolean succession) throws Exception {
    Map<String, Integer> winners = new ConcurrentHashMap<>();
    for (int round = 0; round < RACE_ROUNDS; round++) {
      Case c = succession ? insertSuccession(IN_TEN_MINUTES_SQL) : insertNormal(IN_TEN_MINUTES_SQL);
      Map<String, Integer> outcomes = new ConcurrentHashMap<>();
      List<Throwable> failures = race(() -> abandon(c, outcomes), () -> approve(c, outcomes));

      assertThat(failures).as("round %d 예외(교착 등)", round).isEmpty();
      if (outcomes.containsKey(PAID)) {
        assertThat(outcomes)
            .as("round %d", round)
            .containsExactlyInAnyOrderEntriesOf(Map.of(PAID, 1, INVALID_STATE, 1));
        assertApprovedByPay(c);
        winners.merge("payment", 1, Integer::sum);
      } else {
        assertThat(outcomes)
            .as("round %d", round)
            .containsExactlyInAnyOrderEntriesOf(Map.of(ABANDONED, 1, INVALID_STATE, 1));
        assertReleased(c, ABANDONED);
        assertThat(paymentStatuses(c)).as("round %d 롤백된 결제 시도", round).isEmpty();
        winners.merge("abandon", 1, Integer::sum);
      }
    }
    log.info(
        "3 abandon/approval race succession={} rounds={} winners={}",
        succession,
        RACE_ROUNDS,
        winners);
  }

  // --- 4. 포기 vs 지연 결제 요청(DELAY) ---

  @Test
  @DisplayName("지연 결제 요청이 먼저 커밋되면 users를 기다리던 포기는 PENDING을 보고 PAYMENT_IN_PROGRESS이며 아무것도 바꾸지 않는다")
  void delayRequestFirstThenAbandonInProgress() throws Exception {
    Case c = insertNormal(IN_TEN_MINUTES_SQL);
    Map<String, Integer> outcomes = new ConcurrentHashMap<>();
    List<Map<String, Object>> blockedOn =
        ordered(c.userId(), () -> requestDelay(c, outcomes), () -> abandon(c, outcomes));

    assertThat(tablesOf(blockedOn)).as("포기가 기다린 잠금").containsExactly("users");
    assertThat(outcomes)
        .containsExactlyInAnyOrderEntriesOf(Map.of(DELAY_REQUESTED, 1, PAYMENT_IN_PROGRESS, 1));
    assertHeldWithPending(c);
  }

  @Test
  @DisplayName("포기가 먼저 잠그면 지연 결제 요청은 users에서 기다렸다가 INVALID_STATE이고 PENDING 결제가 생기지 않는다")
  void abandonFirstThenDelayRequestInvalid() throws Exception {
    Case c = insertNormal(IN_TEN_MINUTES_SQL);
    Map<String, Integer> outcomes = new ConcurrentHashMap<>();
    List<Map<String, Object>> blockedOn =
        ordered(c.userId(), () -> abandon(c, outcomes), () -> requestDelay(c, outcomes));

    assertThat(tablesOf(blockedOn)).as("결제가 기다린 잠금").containsExactly("users");
    assertThat(outcomes).containsExactlyInAnyOrderEntriesOf(Map.of(ABANDONED, 1, INVALID_STATE, 1));
    assertReleased(c, ABANDONED);
    assertThat(paymentStatuses(c)).as("롤백된 결제 시도").isEmpty();
  }

  /**
   * 포기가 users를 잡고 예약을 읽은 뒤(스냅샷 생성) slot 잠금에서 멈춘 사이에 지연 결제 요청이 오면, 결제는 users에서 기다려 PENDING을
   * 만들지 못한다. 포기의 잠금 없는 PENDING 확인(hasPending)이 놓칠 수 있는 결제 변경이 그 사이에 생기지 않는다는 것을 본다.
   */
  @Test
  @DisplayName("포기가 slot 잠금을 기다리는 동안 지연 결제 요청은 users에서 기다려, 포기가 ABANDONED이고 결제는 INVALID_STATE다")
  void delayRequestWaitsWhileAbandonWaitsOnSlot() throws Exception {
    Case c = insertNormal(IN_TEN_MINUTES_SQL);
    Map<String, Integer> outcomes = new ConcurrentHashMap<>();
    CountDownLatch startAbandon = new CountDownLatch(1);
    CountDownLatch startPay = new CountDownLatch(1);
    List<Future<?>> futures = new ArrayList<>();
    List<Map<String, Object>> blockedOn = new ArrayList<>();
    futures.add(executor.submit(afterLatch(startAbandon, () -> abandon(c, outcomes))));
    futures.add(executor.submit(afterLatch(startPay, () -> requestDelay(c, outcomes))));
    try {
      transactionTemplate.executeWithoutResult(
          status -> {
            lockSlot(c.slotId());
            startAbandon.countDown();
            awaitLockWaits(1);
            startPay.countDown();
            awaitLockWaits(2);
            blockedOn.addAll(lockWaitDetails());
          });
    } finally {
      startAbandon.countDown();
      startPay.countDown();
    }
    List<Throwable> failures = failuresOf(futures);
    log.info("4c blockedOn={} outcomes={}", blockedOn, outcomes);

    assertThat(failures).as("예외(교착 등)").isEmpty();
    assertThat(tablesOf(blockedOn))
        .as("포기(slot)와 결제(users)가 기다린 잠금")
        .containsExactlyInAnyOrder("slot", "users");
    assertThat(outcomes).containsExactlyInAnyOrderEntriesOf(Map.of(ABANDONED, 1, INVALID_STATE, 1));
    assertReleased(c, ABANDONED);
    assertThat(paymentStatuses(c)).as("롤백된 결제 시도").isEmpty();
  }

  @Test
  @DisplayName("포기와 지연 결제 요청이 동시에 오면 교착 없이 PENDING·HELD 유지이거나 ABANDONED·결제 없음 중 하나다")
  void abandonAndDelayRequestRace() throws Exception {
    Map<String, Integer> winners = new ConcurrentHashMap<>();
    for (int round = 0; round < RACE_ROUNDS; round++) {
      Case c =
          round % 2 == 0 ? insertNormal(IN_TEN_MINUTES_SQL) : insertSuccession(IN_TEN_MINUTES_SQL);
      Map<String, Integer> outcomes = new ConcurrentHashMap<>();
      List<Throwable> failures = race(() -> abandon(c, outcomes), () -> requestDelay(c, outcomes));

      assertThat(failures).as("round %d 예외(교착 등)", round).isEmpty();
      if (outcomes.containsKey(DELAY_REQUESTED)) {
        assertThat(outcomes)
            .as("round %d", round)
            .containsExactlyInAnyOrderEntriesOf(Map.of(DELAY_REQUESTED, 1, PAYMENT_IN_PROGRESS, 1));
        assertHeldWithPending(c);
        winners.merge("payment", 1, Integer::sum);
      } else {
        assertThat(outcomes)
            .as("round %d", round)
            .containsExactlyInAnyOrderEntriesOf(Map.of(ABANDONED, 1, INVALID_STATE, 1));
        assertReleased(c, ABANDONED);
        assertThat(paymentStatuses(c)).as("round %d 롤백된 결제 시도", round).isEmpty();
        winners.merge("abandon", 1, Integer::sum);
      }
    }
    log.info("4 abandon/delay-request race rounds={} winners={}", RACE_ROUNDS, winners);
  }

  // --- 5. PENDING 포기 vs 지연 결제 처리 ---

  @Test
  @DisplayName("지연 결제 처리가 먼저 승인하면 포기는 users에서 기다렸다가 INVALID_STATE이고 CONFIRMED·APPROVED, 환불은 없다")
  void delayedProcessFirstThenAbandonInvalid() throws Exception {
    Case c = insertDue(insertNormal(IN_TEN_MINUTES_SQL));
    Map<String, Integer> outcomes = new ConcurrentHashMap<>();
    List<Map<String, Object>> blockedOn =
        ordered(c.userId(), () -> processDelayed(c, outcomes), () -> abandon(c, outcomes));

    assertThat(tablesOf(blockedOn)).as("포기가 기다린 잠금").containsExactly("users");
    assertThat(outcomes)
        .containsExactlyInAnyOrderEntriesOf(Map.of(DELAYED_DONE, 1, INVALID_STATE, 1));
    assertApprovedByDelayed(c);
  }

  @Test
  @DisplayName(
      "PENDING 상태에서 포기가 먼저면 PAYMENT_IN_PROGRESS로 아무것도 바꾸지 않고, 지연 결제 처리가 승인해 LATE_APPROVAL 환불이 없다")
  void abandonFirstThenDelayedProcessApproves() throws Exception {
    Case c = insertDue(insertNormal(IN_TEN_MINUTES_SQL));
    Map<String, Integer> outcomes = new ConcurrentHashMap<>();
    List<Map<String, Object>> blockedOn =
        ordered(c.userId(), () -> abandon(c, outcomes), () -> processDelayed(c, outcomes));

    assertThat(tablesOf(blockedOn)).as("지연 결제 처리가 기다린 잠금").containsExactly("users");
    assertThat(outcomes)
        .containsExactlyInAnyOrderEntriesOf(Map.of(PAYMENT_IN_PROGRESS, 1, DELAYED_DONE, 1));
    assertApprovedByDelayed(c);
  }

  @Test
  @DisplayName(
      "PENDING 상태의 포기와 지연 결제 처리가 동시에 오면 교착 없이 항상 승인·CONFIRMED이고 포기는 INVALID_STATE나 PAYMENT_IN_PROGRESS다")
  void abandonAndDelayedProcessRace() throws Exception {
    Map<String, Integer> paths = new ConcurrentHashMap<>();
    for (int round = 0; round < RACE_ROUNDS; round++) {
      Case c =
          insertDue(
              round % 2 == 0
                  ? insertNormal(IN_TEN_MINUTES_SQL)
                  : insertSuccession(IN_TEN_MINUTES_SQL));
      Map<String, Integer> outcomes = new ConcurrentHashMap<>();
      List<Throwable> failures =
          race(() -> abandon(c, outcomes), () -> processDelayed(c, outcomes));

      assertThat(failures).as("round %d 예외(교착 등)", round).isEmpty();
      assertThat(outcomes.get(DELAYED_DONE)).as("round %d %s", round, outcomes).isEqualTo(1);
      assertThat(outcomes.keySet())
          .as("round %d", round)
          .containsAnyOf(INVALID_STATE, PAYMENT_IN_PROGRESS)
          .hasSize(2);
      assertApprovedByDelayed(c);
      outcomes.keySet().stream()
          .filter(k -> !k.equals(DELAYED_DONE))
          .forEach(k -> paths.merge(k, 1, Integer::sum));
    }
    log.info("5 abandon/delayed race rounds={} abandonOutcomes={}", RACE_ROUNDS, paths);
  }

  // --- 6. 같은 사용자 포기 vs 같은 날 다른 슬롯 임시 예약 ---

  @Test
  @DisplayName("포기가 먼저 잠그면 같은 날 다른 슬롯 임시 예약은 users에서 기다렸다가 성공한다")
  void abandonFirstThenHoldSucceeds() throws Exception {
    Case c = insertNormal(IN_TEN_MINUTES_SQL);
    Long otherSlot = insertSlot(c.day(), 14, 1, 1);
    Map<String, Integer> outcomes = new ConcurrentHashMap<>();
    List<Map<String, Object>> blockedOn =
        ordered(c.userId(), () -> abandon(c, outcomes), () -> hold(c, otherSlot, outcomes));

    assertThat(tablesOf(blockedOn)).as("임시 예약이 기다린 잠금").containsExactly("users");
    assertThat(outcomes).containsExactlyInAnyOrderEntriesOf(Map.of(ABANDONED, 1, HELD, 1));
    assertReleased(c, ABANDONED);
    assertThat(heldCount(c.userId(), otherSlot)).isEqualTo(1);
    assertThat(slotCounters(otherSlot)).containsExactly(0, 0);
  }

  @Test
  @DisplayName("같은 날 다른 슬롯 임시 예약이 먼저 잠그면 DAILY_LIMIT_EXCEEDED이고 기다리던 포기는 성공한다")
  void holdFirstThenDailyLimitAndAbandonSucceeds() throws Exception {
    Case c = insertNormal(IN_TEN_MINUTES_SQL);
    Long otherSlot = insertSlot(c.day(), 14, 1, 1);
    Map<String, Integer> outcomes = new ConcurrentHashMap<>();
    List<Map<String, Object>> blockedOn =
        ordered(c.userId(), () -> hold(c, otherSlot, outcomes), () -> abandon(c, outcomes));

    assertThat(tablesOf(blockedOn)).as("포기가 기다린 잠금").containsExactly("users");
    assertThat(outcomes)
        .containsExactlyInAnyOrderEntriesOf(Map.of(DAILY_LIMIT_EXCEEDED, 1, ABANDONED, 1));
    assertReleased(c, ABANDONED);
    assertThat(heldCount(c.userId(), otherSlot)).isZero();
    assertThat(slotCounters(otherSlot)).containsExactly(1, 0);
  }

  @Test
  @DisplayName("같은 사용자의 포기와 같은 날 다른 슬롯 임시 예약이 동시에 오면 교착 없이 포기는 성공하고 1인 한도를 지킨다")
  void abandonAndSameDayHoldRace() throws Exception {
    Map<String, Integer> paths = new ConcurrentHashMap<>();
    for (int round = 0; round < RACE_ROUNDS; round++) {
      Case c =
          round % 2 == 0 ? insertNormal(IN_TEN_MINUTES_SQL) : insertSuccession(IN_TEN_MINUTES_SQL);
      Long otherSlot = insertSlot(c.day(), 14, 1, 1);
      Map<String, Integer> outcomes = new ConcurrentHashMap<>();
      List<Throwable> failures =
          race(() -> abandon(c, outcomes), () -> hold(c, otherSlot, outcomes));

      assertThat(failures).as("round %d 예외(교착 등)", round).isEmpty();
      assertReleased(c, ABANDONED);
      if (outcomes.containsKey(HELD)) {
        assertThat(outcomes)
            .as("round %d", round)
            .containsExactlyInAnyOrderEntriesOf(Map.of(ABANDONED, 1, HELD, 1));
        assertThat(heldCount(c.userId(), otherSlot)).isEqualTo(1);
        assertThat(slotCounters(otherSlot)).containsExactly(0, 0);
        paths.merge("abandon-then-hold", 1, Integer::sum);
      } else {
        assertThat(outcomes)
            .as("round %d", round)
            .containsExactlyInAnyOrderEntriesOf(Map.of(ABANDONED, 1, DAILY_LIMIT_EXCEEDED, 1));
        assertThat(heldCount(c.userId(), otherSlot)).isZero();
        assertThat(slotCounters(otherSlot)).containsExactly(1, 0);
        paths.merge("hold-then-abandon", 1, Integer::sum);
      }
    }
    log.info("6 abandon/hold race rounds={} paths={}", RACE_ROUNDS, paths);
  }

  // --- 경우별 준비 ---

  /**
   * 정원 1 슬롯의 HELD 1건(예약자 U). 승계면 U의 OFFERED 대기와 다음 순번 WAITING 대기(다른 사용자)가 있다. paymentId는 지연 결제
   * 경우에만 있다.
   */
  private record Case(
      int day,
      Long slotId,
      Long userId,
      Long reservationId,
      Long waitlistId,
      Long nextUserId,
      Long next,
      Long paymentId) {
    boolean succession() {
      return waitlistId != null;
    }

    Case withPayment(Long id) {
      return new Case(day, slotId, userId, reservationId, waitlistId, nextUserId, next, id);
    }
  }

  private Case insertNormal(String expiresAtSql) {
    int day = nextDay++;
    Long slotId = insertSlot(day, 10, 1, 0);
    Long userId = insertUser();
    Long reservationId = insertHeld(userId, slotId, "NORMAL", null, expiresAtSql);
    return new Case(day, slotId, userId, reservationId, null, null, null, null);
  }

  private Case insertSuccession(String expiresAtSql) {
    int day = nextDay++;
    Long slotId = insertSlot(day, 10, 1, 0);
    Long userId = insertUser();
    jdbcTemplate.update(
        "INSERT INTO waitlist (user_id, slot_id, status, offered_at, created_at) "
            + "VALUES (?, ?, 'OFFERED', NOW(6) - INTERVAL 1 MINUTE, NOW(6) - INTERVAL 60 SECOND)",
        userId,
        slotId);
    Long waitlistId = lastId("waitlist");
    Long reservationId = insertHeld(userId, slotId, "SUCCESSION", waitlistId, expiresAtSql);
    Long nextUserId = insertUser();
    jdbcTemplate.update(
        "INSERT INTO waitlist (user_id, slot_id, status, created_at) "
            + "VALUES (?, ?, 'WAITING', NOW(6) - INTERVAL 20 SECOND)",
        nextUserId,
        slotId);
    Long next = lastId("waitlist");
    return new Case(day, slotId, userId, reservationId, waitlistId, nextUserId, next, null);
  }

  /** 실제 DELAY 결제로 PENDING을 만든 뒤 PG 응답 시각을 지나게 옮긴다. 예약 기한은 그대로 남아 있어 처리하면 승인이다. */
  private Case insertDue(Case c) {
    Long paymentId =
        paymentService
            .pay(
                c.userId(),
                c.reservationId(),
                new CreatePaymentRequest("DELAY", UUID.randomUUID().toString()))
            .paymentId();
    jdbcTemplate.update(
        "UPDATE payment SET pg_respond_at = NOW(6) - INTERVAL 1 SECOND WHERE id = ?", paymentId);
    return c.withPayment(paymentId);
  }

  // --- 실행 ---

  private void abandon(Case c, Map<String, Integer> outcomes) {
    recordOutcome(
        outcomes, ABANDONED, () -> reservationService.abandon(c.userId(), c.reservationId()));
  }

  private void abandonBeforeDeadline(Case c, Map<String, Integer> outcomes) {
    recordOutcome(
        outcomes,
        ABANDONED,
        () ->
            atTimestamp(
                BEFORE_DEADLINE, () -> reservationService.abandon(c.userId(), c.reservationId())));
  }

  private void expireAtDeadline(Case c, Map<String, Integer> outcomes) {
    recordOutcome(
        outcomes,
        EXPIRED,
        () -> atTimestamp(AT_DEADLINE, () -> reservationExpiryService.expire(c.reservationId())));
  }

  private void approve(Case c, Map<String, Integer> outcomes) {
    recordOutcome(
        outcomes,
        PAID,
        () ->
            paymentService.pay(
                c.userId(),
                c.reservationId(),
                new CreatePaymentRequest("APPROVE", UUID.randomUUID().toString())));
  }

  private void requestDelay(Case c, Map<String, Integer> outcomes) {
    recordOutcome(
        outcomes,
        DELAY_REQUESTED,
        () ->
            paymentService.pay(
                c.userId(),
                c.reservationId(),
                new CreatePaymentRequest("DELAY", UUID.randomUUID().toString())));
  }

  private void processDelayed(Case c, Map<String, Integer> outcomes) {
    recordOutcome(outcomes, DELAYED_DONE, () -> delayedPaymentService.process(c.paymentId()));
  }

  private void hold(Case c, Long slotId, Map<String, Integer> outcomes) {
    recordOutcome(
        outcomes,
        HELD,
        () -> assertThat(reservationService.hold(c.userId(), slotId).created()).isTrue());
  }

  /**
   * 성공이면 okLabel, 업무 오류면 오류 코드로 센다. PAYMENT_EXPIRED는 data의 예약 종류까지 붙인다. 그 밖의 예외(교착 등)는 그대로 던진다.
   */
  private static void recordOutcome(Map<String, Integer> outcomes, String okLabel, Runnable work) {
    try {
      work.run();
      outcomes.merge(okLabel, 1, Integer::sum);
    } catch (BusinessException e) {
      String label = e.getErrorCode().name();
      if (e.getData() instanceof PaymentService.ExpiredData data) {
        label += ":" + data.type();
      }
      outcomes.merge(label, 1, Integer::sum);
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

  private static Callable<Void> afterLatch(CountDownLatch latch, Runnable work) {
    return () -> {
      awaitLatch(latch);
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

  private void lockSlot(Long slotId) {
    jdbcTemplate.queryForObject("SELECT id FROM slot WHERE id = ? FOR UPDATE", Long.class, slotId);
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

  /**
   * 포기(ABANDONED)나 만료(TIMEOUT) 한쪽만 HELD → EXPIRED로 바꿨다. 일반은 remaining +1, 승계는 대기 OFFER_EXPIRED·pending
   * +1·OfferExpired 1건이고 이력은 같은 eventId로 2행이다. 알림은 승계 만료(TIMEOUT)일 때만 OFFER_EXPIRED 1건이다.
   */
  private void assertReleased(Case c, String reason) {
    assertThat(
            jdbcTemplate.queryForObject(
                "SELECT CONCAT(status, ':', close_reason) FROM reservation WHERE id = ?",
                String.class,
                c.reservationId()))
        .isEqualTo("EXPIRED:" + reason);
    if (!c.succession()) {
      assertThat(slotCounters(c.slotId())).as("[remaining, pending]").containsExactly(1, 0);
      assertThat(offerExpiredOutboxCount(c)).as("OfferExpired outbox").isZero();
      assertThat(historiesOf(c)).containsExactly("RESERVATION:HELD>EXPIRED:" + reason);
      assertThat(notificationTypesOf(c.userId())).as("알림").isEmpty();
      return;
    }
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

  /** 결제 승인이 이겼다. CONFIRMED(승계면 ASSIGNED), 결제 APPROVED 1건, 자리·이벤트·포기 흔적 없음. */
  private void assertApprovedByPay(Case c) {
    assertConfirmed(c);
    List<String> expected = new ArrayList<>();
    expected.add("RESERVATION:HELD>CONFIRMED:");
    if (c.succession()) {
      expected.add("WAITLIST:OFFERED>ASSIGNED:");
    }
    expected.add("PAYMENT:>REQUESTED:");
    expected.add("PAYMENT:REQUESTED>APPROVED:");
    assertThat(historiesOf(c)).containsExactlyInAnyOrderElementsOf(expected);
  }

  /** 지연 결제 처리가 승인했다. CONFIRMED(승계면 ASSIGNED), 결제 APPROVED 1건, LATE_APPROVAL 환불·REFUNDED 알림 없음. */
  private void assertApprovedByDelayed(Case c) {
    assertConfirmed(c);
    List<String> expected = new ArrayList<>();
    expected.add("PAYMENT:>REQUESTED:");
    expected.add("PAYMENT:REQUESTED>PENDING:");
    expected.add("RESERVATION:HELD>CONFIRMED:");
    if (c.succession()) {
      expected.add("WAITLIST:OFFERED>ASSIGNED:");
    }
    expected.add("PAYMENT:PENDING>APPROVED:");
    assertThat(historiesOf(c)).containsExactlyInAnyOrderElementsOf(expected);
    assertThat(
            count(
                "SELECT COUNT(*) FROM payment WHERE reservation_id = ? AND refund_reason IS NOT NULL",
                c.reservationId()))
        .as("환불")
        .isZero();
  }

  private void assertConfirmed(Case c) {
    assertThat(
            jdbcTemplate.queryForObject(
                "SELECT status FROM reservation WHERE id = ?", String.class, c.reservationId()))
        .isEqualTo("CONFIRMED");
    if (c.succession()) {
      assertThat(waitlistStatus(c.waitlistId())).isEqualTo("ASSIGNED");
      assertThat(waitlistStatus(c.next())).isEqualTo("WAITING");
    }
    assertThat(paymentStatuses(c)).containsExactly("APPROVED");
    assertThat(slotCounters(c.slotId())).as("[remaining, pending]").containsExactly(0, 0);
    assertThat(offerExpiredOutboxCount(c)).as("OfferExpired outbox").isZero();
    assertThat(notificationTypesOf(c.userId())).as("알림").isEmpty();
  }

  /** 지연 결제 요청이 이겼다. 예약 HELD 그대로, 결제 PENDING 1건, 자리·이벤트·포기 흔적 없음. */
  private void assertHeldWithPending(Case c) {
    assertThat(
            jdbcTemplate.queryForObject(
                "SELECT status FROM reservation WHERE id = ?", String.class, c.reservationId()))
        .isEqualTo("HELD");
    if (c.succession()) {
      assertThat(waitlistStatus(c.waitlistId())).isEqualTo("OFFERED");
    }
    assertThat(paymentStatuses(c)).containsExactly("PENDING");
    assertThat(slotCounters(c.slotId())).as("[remaining, pending]").containsExactly(0, 0);
    assertThat(offerExpiredOutboxCount(c)).as("OfferExpired outbox").isZero();
    assertThat(historiesOf(c))
        .containsExactlyInAnyOrder("PAYMENT:>REQUESTED:", "PAYMENT:REQUESTED>PENDING:");
  }

  /** docs/erd.md 정합성 검사 쿼리 ①·②·③·④. */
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
  }

  // --- 조회 ---

  /** 이 경우의 예약·대기·결제 이력 "대상:from>to:reason"을 남긴 순서대로. from·reason이 없으면 빈 문자열이다. */
  private List<String> historiesOf(Case c) {
    return jdbcTemplate.queryForList(
        "SELECT CONCAT(target_type, ':', COALESCE(from_status, ''), '>', to_status, ':', "
            + "COALESCE(reason, '')) FROM status_history "
            + "WHERE (target_type = 'RESERVATION' AND target_id = ?) "
            + "OR (target_type = 'WAITLIST' AND target_id = ?) "
            + "OR (target_type = 'PAYMENT' AND target_id IN "
            + "(SELECT id FROM payment WHERE reservation_id = ?)) ORDER BY id",
        String.class,
        c.reservationId(),
        c.waitlistId() == null ? -1L : c.waitlistId(),
        c.reservationId());
  }

  private List<String> paymentStatuses(Case c) {
    return jdbcTemplate.queryForList(
        "SELECT status FROM payment WHERE reservation_id = ? ORDER BY id",
        String.class,
        c.reservationId());
  }

  private List<String> notificationTypesOf(Long userId) {
    return jdbcTemplate.queryForList(
        "SELECT type FROM notification WHERE user_id = ? ORDER BY id", String.class, userId);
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

  private int heldCount(Long userId, Long slotId) {
    return count(
        "SELECT COUNT(*) FROM reservation WHERE user_id = ? AND slot_id = ? AND status = 'HELD'",
        userId,
        slotId);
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
    String key = "abandon-cc-" + UUID.randomUUID().toString().substring(0, 8);
    jdbcTemplate.update(
        "INSERT INTO facility (source_key, name, area_name, lat, lng, pay_type, source_updated_at) "
            + "VALUES (?, '응봉공원 테니스장', '성동구', 37.5, 127.0, 'PAID', '2026-12-01')",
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
    String email = "abandon-cc-" + UUID.randomUUID() + "@example.com";
    jdbcTemplate.update(
        "INSERT INTO users (email, password_hash, name, terms_agreed_at) "
            + "VALUES (?, 'hash', '김민수', NOW(6))",
        email);
    return jdbcTemplate.queryForObject("SELECT id FROM users WHERE email = ?", Long.class, email);
  }

  /** day일 뒤 hour시에 시작하는 유료 슬롯. 시각은 DB 시각 기준이다. */
  private Long insertSlot(int day, int hour, int capacity, int remaining) {
    String startAt =
        "TIMESTAMP(CURDATE()) + INTERVAL %d DAY + INTERVAL %d HOUR".formatted(day, hour);
    jdbcTemplate.update(
        "INSERT INTO slot (space_id, start_at, end_at, price, capacity, remaining, pending_assignment) "
            + "VALUES (?, %1$s, %1$s + INTERVAL 2 HOUR, 6000, ?, ?, 0)".formatted(startAt),
        spaceId,
        capacity,
        remaining);
    return lastId("slot");
  }

  private Long insertHeld(
      Long userId, Long slotId, String type, Long waitlistId, String expiresAtSql) {
    jdbcTemplate.update(
        "INSERT INTO reservation (reservation_no, user_id, slot_id, type, waitlist_id, expires_at, status) "
            + "VALUES (?, ?, ?, ?, ?, %s, 'HELD')".formatted(expiresAtSql),
        "FP-ABN-%06d".formatted(++sequence),
        userId,
        slotId,
        type,
        waitlistId);
    return lastId("reservation");
  }

  private Long lastId(String table) {
    return jdbcTemplate.queryForObject("SELECT MAX(id) FROM " + table, Long.class);
  }
}
