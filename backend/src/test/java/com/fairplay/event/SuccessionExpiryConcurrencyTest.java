package com.fairplay.event;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.fairplay.TestcontainersConfiguration;
import com.fairplay.event.payload.OfferExpiredPayload;
import com.fairplay.event.payload.ReservationCancelledPayload;
import com.fairplay.global.error.BusinessException;
import com.fairplay.payment.DelayedPaymentService;
import com.fairplay.payment.PaymentService;
import com.fairplay.payment.dto.CreatePaymentRequest;
import com.fairplay.reservation.ReservationExpiryService;
import com.fairplay.reservation.ReservationService;
import com.fairplay.waitlist.WaitlistService;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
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
 * 승계 예약 만료 → 다음 순번 배정(#71)의 동시성 테스트.
 *
 * <p>만료는 실제 {@link ReservationExpiryService#expire}, 배정은 실제 경로({@link InboxService#process} → {@code
 * OfferExpiredHandler}·{@code ReservationCancelledHandler} → {@code SuccessionService})로 돌린다.
 *
 * <ul>
 *   <li>결제와 만료가 겹치는 경우는 두 세션의 DB 시각을 {@code SET timestamp}로 기한 앞/정각에 고정해, 둘 다 조건을 만족하는 순간을
 *       sleep 없이 만든다 (ReservationExpiryConcurrencyTest와 같은 방법).
 *   <li>순서를 고정할 때는 users 행을 먼저 잡아 두고 상대가 잠금을 기다리는 것(performance_schema.data_lock_waits)을 본 뒤 놓는다.
 *   <li>교착은 각 스레드의 예외와 InnoDB 교착 카운터(INNODB_METRICS lock_deadlocks)로 확인한다.
 *   <li>끝날 때마다 docs/erd.md 정합성 검사 ①~④가 0행인지 본다.
 * </ul>
 *
 * <p>컨텍스트(MySQL·Kafka 컨테이너)를 함께 쓰도록 설정을 SuccessionConcurrencyTest와 똑같이 둔다.
 */
@SpringBootTest(properties = "spring.datasource.hikari.maximum-pool-size=30")
@Import(TestcontainersConfiguration.class)
class SuccessionExpiryConcurrencyTest {

  private static final Logger log = LoggerFactory.getLogger(SuccessionExpiryConcurrencyTest.class);
  private static final long TIMEOUT_SECONDS = 30;
  private static final Duration TIMEOUT = Duration.ofSeconds(TIMEOUT_SECONDS);
  private static final Duration POLL = Duration.ofMillis(50);
  private static final int RACE_ROUNDS = 10;
  private static final int DUPLICATE_CALLS = 10;
  private static final String NOT_LOCKED_MESSAGE = "first waiting user was not locked";

  /** 결제 쪽 세션 시각. 기한(DEADLINE) 1초 전이라 결제 조건(expires_at > NOW)을 만족한다. */
  private static final long BEFORE_DEADLINE = 1_800_000_000L;

  /** 만료 쪽 세션 시각. 기한 정각이라 만료 조건(expires_at <= NOW)을 만족한다. */
  private static final long AT_DEADLINE = 1_800_000_001L;

  private static final String DEADLINE_SQL = "FROM_UNIXTIME(" + AT_DEADLINE + ")";

  private static final String PROCESSED = "PROCESSED";
  private static final String EXPIRED = "EXPIRED";
  private static final String PAID = "PAID";
  private static final String DELAYED_DONE = "DELAYED_DONE";
  private static final String REGISTERED = "REGISTERED";
  private static final String RETRY_NEEDED = "RETRY_NEEDED";
  private static final String SLOT_AVAILABLE = "SLOT_AVAILABLE";
  private static final String PAYMENT_EXPIRED_SUCCESSION = "PAYMENT_EXPIRED:SUCCESSION";

  @Autowired InboxService inboxService;
  @Autowired ReservationService reservationService;
  @Autowired WaitlistService waitlistService;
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

  // --- 1. 승계 HELD 만료 vs 같은 예약 결제 승인 ---

  @Test
  @DisplayName(
      "결제 승인이 먼저 잠그면 만료는 users에서 기다렸다가 INVALID_STATE이고 CONFIRMED·ASSIGNED, OfferExpired는 없다")
  void approvalFirstThenExpirySkips() throws Exception {
    PayCase c = insertPayCase();
    Map<String, Integer> outcomes = new ConcurrentHashMap<>();
    List<Map<String, Object>> blockedOn =
        ordered(c.userId(), () -> pay(c, outcomes), () -> expireAtDeadline(c, outcomes));

    assertThat(tablesOf(blockedOn)).as("만료가 기다린 잠금").containsExactly("users");
    assertThat(outcomes).containsExactlyInAnyOrderEntriesOf(Map.of(PAID, 1, "INVALID_STATE", 1));
    assertApproved(c, "APPROVED", 4);
  }

  @Test
  @DisplayName(
      "만료가 먼저 잠그면 결제는 users에서 기다렸다가 PAYMENT_EXPIRED(SUCCESSION)이고 OFFER_EXPIRED·pending+1·OfferExpired 1행이다")
  void expiryFirstThenPaymentExpired() throws Exception {
    PayCase c = insertPayCase();
    Map<String, Integer> outcomes = new ConcurrentHashMap<>();
    List<Map<String, Object>> blockedOn =
        ordered(c.userId(), () -> expireAtDeadline(c, outcomes), () -> pay(c, outcomes));

    assertThat(tablesOf(blockedOn)).as("결제가 기다린 잠금").containsExactly("users");
    assertThat(outcomes)
        .containsExactlyInAnyOrderEntriesOf(Map.of(EXPIRED, 1, PAYMENT_EXPIRED_SUCCESSION, 1));
    assertExpired(c, List.of(), 2);
    assertThat(count("SELECT COUNT(*) FROM payment")).as("롤백된 결제 시도").isZero();
    assertNextOfferedAfterEvent(c);
  }

  @Test
  @DisplayName("승계 HELD 만료와 결제 승인이 동시에 오면 교착 없이 한쪽만 성공하고 결과가 둘 중 하나로 맞는다")
  void expiryAndApprovalRace() throws Exception {
    Map<String, Integer> winners = new ConcurrentHashMap<>();
    for (int round = 0; round < RACE_ROUNDS; round++) {
      PayCase c = insertPayCase();
      Map<String, Integer> outcomes = new ConcurrentHashMap<>();
      List<Throwable> failures = race(() -> pay(c, outcomes), () -> expireAtDeadline(c, outcomes));

      assertThat(failures).as("round %d 예외(교착 등)", round).isEmpty();
      if (outcomes.containsKey(PAID)) {
        assertThat(outcomes)
            .as("round %d", round)
            .containsExactlyInAnyOrderEntriesOf(Map.of(PAID, 1, "INVALID_STATE", 1));
        assertApproved(c, "APPROVED", 4);
        winners.merge("payment", 1, Integer::sum);
      } else {
        assertThat(outcomes)
            .as("round %d", round)
            .containsExactlyInAnyOrderEntriesOf(Map.of(EXPIRED, 1, PAYMENT_EXPIRED_SUCCESSION, 1));
        assertExpired(c, List.of(), 2);
        assertNextOfferedAfterEvent(c);
        winners.merge("expiry", 1, Integer::sum);
      }
    }
    log.info("1c expiry/approval race rounds={} winners={}", RACE_ROUNDS, winners);
  }

  // --- 2. 승계 HELD 만료 vs 지연 결제 응답 처리 ---

  @Test
  @DisplayName("지연 결제 처리가 먼저 잠그면 승인·ASSIGNED이고 만료는 INVALID_STATE, 알림·OfferExpired는 없다")
  void delayedFirstThenExpirySkips() throws Exception {
    PayCase c = insertDelayedCase();
    Map<String, Integer> outcomes = new ConcurrentHashMap<>();
    List<Map<String, Object>> blockedOn =
        ordered(c.userId(), () -> processDelayed(c, outcomes), () -> expireAtDeadline(c, outcomes));

    assertThat(tablesOf(blockedOn)).as("만료가 기다린 잠금").containsExactly("users");
    assertThat(outcomes)
        .containsExactlyInAnyOrderEntriesOf(Map.of(DELAYED_DONE, 1, "INVALID_STATE", 1));
    assertApproved(c, "APPROVED", 5);
  }

  @Test
  @DisplayName(
      "만료가 먼저 잠그면 지연 결제는 LATE_APPROVAL 환불·REFUNDED 알림이고 만료는 OFFER_EXPIRED·OfferExpired 1행이다")
  void expiryFirstThenDelayedRefunds() throws Exception {
    PayCase c = insertDelayedCase();
    Map<String, Integer> outcomes = new ConcurrentHashMap<>();
    List<Map<String, Object>> blockedOn =
        ordered(c.userId(), () -> expireAtDeadline(c, outcomes), () -> processDelayed(c, outcomes));

    assertThat(tablesOf(blockedOn)).as("지연 결제 처리가 기다린 잠금").containsExactly("users");
    assertThat(outcomes).containsExactlyInAnyOrderEntriesOf(Map.of(EXPIRED, 1, DELAYED_DONE, 1));
    assertExpired(c, List.of("REFUNDED"), 5);
    assertRefunded(c);
    assertNextOfferedAfterEvent(c);
  }

  @Test
  @DisplayName("승계 HELD 만료와 지연 결제 처리가 동시에 오면 교착 없이 승인·ASSIGNED이거나 환불·만료다")
  void expiryAndDelayedRace() throws Exception {
    Map<String, Integer> winners = new ConcurrentHashMap<>();
    for (int round = 0; round < RACE_ROUNDS; round++) {
      PayCase c = insertDelayedCase();
      Map<String, Integer> outcomes = new ConcurrentHashMap<>();
      List<Throwable> failures =
          race(() -> processDelayed(c, outcomes), () -> expireAtDeadline(c, outcomes));

      assertThat(failures).as("round %d 예외(교착 등)", round).isEmpty();
      if (outcomes.containsKey("INVALID_STATE")) {
        assertThat(outcomes)
            .as("round %d", round)
            .containsExactlyInAnyOrderEntriesOf(Map.of(DELAYED_DONE, 1, "INVALID_STATE", 1));
        assertApproved(c, "APPROVED", 5);
        winners.merge("delayed", 1, Integer::sum);
      } else {
        assertThat(outcomes)
            .as("round %d", round)
            .containsExactlyInAnyOrderEntriesOf(Map.of(EXPIRED, 1, DELAYED_DONE, 1));
        assertExpired(c, List.of("REFUNDED"), 5);
        assertRefunded(c);
        assertNextOfferedAfterEvent(c);
        winners.merge("expiry", 1, Integer::sum);
      }
    }
    log.info("2c expiry/delayed race rounds={} winners={}", RACE_ROUNDS, winners);
  }

  // --- 3. 같은 승계 예약 만료 동시 ---

  @Test
  @DisplayName("같은 승계 HELD를 동시에 열 번 만료하면 1번만 성공하고 OfferExpired·이력·알림은 1번, pending은 1만 늘어난다")
  void duplicateSuccessionExpiry() throws Exception {
    PayCase c = insertExpiredCase();
    Map<String, Integer> outcomes = new ConcurrentHashMap<>();
    List<Runnable> calls = new ArrayList<>();
    for (int i = 0; i < DUPLICATE_CALLS; i++) {
      calls.add(
          () ->
              recordOutcome(
                  outcomes, EXPIRED, () -> reservationExpiryService.expire(c.reservationId())));
    }
    List<Throwable> failures = raceAll(calls);
    log.info("3 outcomes={}", outcomes);

    assertThat(failures).as("예외(교착 등)").isEmpty();
    assertThat(outcomes)
        .containsExactlyInAnyOrderEntriesOf(
            Map.of(EXPIRED, 1, "INVALID_STATE", DUPLICATE_CALLS - 1));
    assertExpired(c, List.of(), 2);
    assertNextOfferedAfterEvent(c);
  }

  // --- 4. 같은 OfferExpired 동시 처리 ---

  @Test
  @DisplayName("같은 OfferExpired를 두 스레드가 동시에 처리하면 나중 처리는 inbox에서 기다렸다가 건너뛰어 OFFERED는 1명이다")
  void sameOfferExpiredConcurrentlyAssignsOnce() throws Exception {
    PayCase c = insertExpiredCase();
    UUID eventId = expire(c);

    Map<String, Integer> outcomes = new ConcurrentHashMap<>();
    CountDownLatch startFirst = new CountDownLatch(1);
    CountDownLatch startSecond = new CountDownLatch(1);
    List<Future<?>> futures = new ArrayList<>();
    List<Map<String, Object>> bothBlockedOn = new ArrayList<>();
    futures.add(
        executor.submit(
            afterLatch(startFirst, () -> processExpiredRecording(eventId, c, outcomes))));
    futures.add(
        executor.submit(
            afterLatch(startSecond, () -> processExpiredRecording(eventId, c, outcomes))));
    try {
      // 다음 순번의 users 행을 먼저 잡아 먼저 처리가 배정 도중에 멈춰 있게 한다
      transactionTemplate.executeWithoutResult(
          status -> {
            lockUser(c.nextUserId());
            startFirst.countDown();
            awaitLockWaits(1);
            startSecond.countDown();
            awaitLockWaits(2);
            bothBlockedOn.addAll(lockWaitDetails());
          });
    } finally {
      startFirst.countDown();
      startSecond.countDown();
    }
    List<Throwable> failures = failuresOf(futures);
    log.info("4a bothBlockedOn={} outcomes={}", bothBlockedOn, outcomes);

    assertThat(failures).as("처리 쪽 예외(교착 등)").isEmpty();
    assertThat(tablesOf(bothBlockedOn))
        .as("먼저 처리(users)와 나중 처리(inbox)가 기다린 잠금")
        .containsExactlyInAnyOrder("users", "inbox");
    assertThat(outcomes).containsExactlyInAnyOrderEntriesOf(Map.of(PROCESSED, 2));
    assertOfferedOnceAfterEvent(c, eventId);
  }

  @Test
  @DisplayName("같은 OfferExpired를 네 스레드가 한꺼번에 처리해도 교착 없이 inbox 1행, OFFERED 1명, 이력·알림은 한 번이다")
  void sameOfferExpiredRaceAssignsOnce() throws Exception {
    for (int round = 0; round < RACE_ROUNDS; round++) {
      PayCase c = insertExpiredCase();
      UUID eventId = expire(c);
      Map<String, Integer> outcomes = new ConcurrentHashMap<>();
      List<Runnable> calls = new ArrayList<>();
      for (int i = 0; i < 4; i++) {
        calls.add(() -> processExpiredRecording(eventId, c, outcomes));
      }
      List<Throwable> failures = raceAll(calls);

      assertThat(failures).as("round %d 예외(교착 등)", round).isEmpty();
      assertThat(outcomes)
          .as("round %d", round)
          .containsExactlyInAnyOrderEntriesOf(Map.of(PROCESSED, 4));
      assertOfferedOnceAfterEvent(c, eventId);
    }
  }

  // --- 5. 같은 슬롯 OfferExpired + ReservationCancelled ---

  @Test
  @DisplayName(
      "한 슬롯의 OfferExpired와 ReservationCancelled를 동시에 처리하면 교착 없이 서로 다른 두 대기자가 OFFERED, pending 0이다")
  void offerExpiredAndCancelOnSameSlot() throws Exception {
    TwoEventCase c = insertTwoEventCase();
    Map<String, Integer> outcomes = new ConcurrentHashMap<>();
    CountDownLatch ready = new CountDownLatch(2);
    CountDownLatch start = new CountDownLatch(1);
    List<Future<?>> futures = new ArrayList<>();
    List<Map<String, Object>> blockedOn = new ArrayList<>();
    try {
      futures.add(
          executor.submit(startTogether(ready, start, () -> processTwoEventExpired(c, outcomes))));
      futures.add(
          executor.submit(
              startTogether(ready, start, () -> processTwoEventCancelled(c, outcomes))));
      assertThat(ready.await(TIMEOUT_SECONDS, TimeUnit.SECONDS)).isTrue();
      // 1순위의 users 행을 먼저 잡아 두 처리가 모두 같은 곳에서 기다리게 한 뒤 놓는다
      transactionTemplate.executeWithoutResult(
          status -> {
            lockUser(c.firstUserId());
            start.countDown();
            awaitLockWaits(2);
            blockedOn.addAll(lockWaitDetails());
          });
    } finally {
      start.countDown();
    }
    List<Throwable> failures = failuresOf(futures);
    log.info("5a blockedOn={} outcomes={}", blockedOn, outcomes);

    assertThat(failures).as("처리 쪽 예외(교착 등)").isEmpty();
    assertThat(tablesOf(blockedOn)).as("두 처리가 기다린 잠금").containsExactly("users", "users");
    assertThat(outcomes).containsExactlyInAnyOrderEntriesOf(Map.of(PROCESSED, 2));
    assertTwoEventCaseAssigned(c);
  }

  @Test
  @DisplayName("한 슬롯의 OfferExpired와 ReservationCancelled가 동시에 와도 매번 교착 없이 1·2순위만 OFFERED다")
  void offerExpiredAndCancelOnSameSlotRace() throws Exception {
    for (int round = 0; round < RACE_ROUNDS; round++) {
      TwoEventCase c = insertTwoEventCase();
      Map<String, Integer> outcomes = new ConcurrentHashMap<>();
      List<Throwable> failures =
          race(
              () -> processTwoEventExpired(c, outcomes),
              () -> processTwoEventCancelled(c, outcomes));

      assertThat(failures).as("round %d 예외(교착 등)", round).isEmpty();
      assertThat(outcomes)
          .as("round %d", round)
          .containsExactlyInAnyOrderEntriesOf(Map.of(PROCESSED, 2));
      assertTwoEventCaseAssigned(c);
    }
  }

  // --- 6. 슬롯을 가로지르는 만료·배정 ---

  /**
   * 사용자 U가 슬롯 A의 승계 HELD(기한 지남)를 갖고 같은 날 슬롯 B에 1순위로 대기한다. A 만료(U → slot A)와 B 배정(U 포함 users → slot B)이
   * 동시에 온다. 만료가 먼저면 U가 B에서 OFFERED, 배정이 먼저면 U는 A HELD 때문에 SKIPPED_LIMIT이고 2순위가 OFFERED다.
   */
  @Test
  @DisplayName("한 사용자의 슬롯 A 승계 만료와 슬롯 B 배정이 동시에 오면 교착 없이 어느 쪽이 이겨도 1인 한도를 지킨다")
  void crossSlotExpiryAndAssignmentRace() throws Exception {
    Map<String, Integer> winners = new ConcurrentHashMap<>();
    for (int round = 0; round < RACE_ROUNDS; round++) {
      CrossSlotCase c = insertCrossSlotCase();
      Map<String, Integer> outcomes = new ConcurrentHashMap<>();
      List<Throwable> failures =
          race(
              () ->
                  recordOutcome(
                      outcomes, EXPIRED, () -> reservationExpiryService.expire(c.heldOnA())),
              () -> processCancelledRecording(c.eventOnB(), c.slotB(), c.cancelledOnB(), outcomes));

      assertThat(failures).as("round %d 예외(교착 등)", round).isEmpty();
      assertThat(outcomes)
          .as("round %d", round)
          .containsExactlyInAnyOrderEntriesOf(Map.of(EXPIRED, 1, PROCESSED, 1));
      assertThat(reservationStatus(c.heldOnA())).isEqualTo("EXPIRED");
      assertThat(slotCounters(c.slotA())).containsExactly(0, 1);
      List<String> onB = waitlistStatuses(c.userOnB(), c.secondOnB());
      if (onB.get(0).equals("OFFERED")) {
        assertThat(onB).as("round %d", round).containsExactly("OFFERED", "WAITING");
        assertThat(successionHeldWaitlistIds(c.slotB())).containsExactly(c.userOnB());
        winners.merge("expiry", 1, Integer::sum);
      } else {
        assertThat(onB).as("round %d", round).containsExactly("SKIPPED_LIMIT", "OFFERED");
        assertThat(successionHeldWaitlistIds(c.slotB())).containsExactly(c.secondOnB());
        winners.merge("assignment", 1, Integer::sum);
      }
      assertThat(slotCounters(c.slotB())).containsExactly(0, 0);
      // A의 OfferExpired도 처리해 둔다. A에는 대기자가 없어 자리를 일반 예약으로 연다(#72)
      processExpired(latestOfferExpiredEventId(), c.slotA(), c.heldOnA(), c.waitlistOnA());
      assertThat(slotCounters(c.slotA())).containsExactly(1, 0);
    }
    log.info("6a cross-slot expiry/assignment race rounds={} winners={}", RACE_ROUNDS, winners);
  }

  /** 경합 반복에서 잘 나오지 않는 "배정이 먼저" 순서를 고정한다. */
  @Test
  @DisplayName("슬롯 B 배정이 커밋 전이면 같은 사용자의 슬롯 A 승계 만료는 users에서 기다리고, 배정은 그 사용자를 SKIPPED_LIMIT로 넘긴다")
  void crossSlotAssignmentFirstThenExpiryWaits() throws Exception {
    CrossSlotCase c = insertCrossSlotCase();
    Map<String, Integer> outcomes = new ConcurrentHashMap<>();
    CountDownLatch uncommitted = new CountDownLatch(1);
    CountDownLatch commit = new CountDownLatch(1);
    CountDownLatch startExpiry = new CountDownLatch(1);
    List<Future<?>> futures = new ArrayList<>();
    List<Map<String, Object>> expiryBlockedOn = new ArrayList<>();
    futures.add(
        submitUncommitted(
            uncommitted,
            commit,
            () -> processCancelledRecording(c.eventOnB(), c.slotB(), c.cancelledOnB(), outcomes)));
    futures.add(
        executor.submit(
            afterLatch(
                startExpiry,
                () ->
                    recordOutcome(
                        outcomes, EXPIRED, () -> reservationExpiryService.expire(c.heldOnA())))));
    try {
      awaitLatch(uncommitted);
      startExpiry.countDown();
      awaitLockWaits(1);
      expiryBlockedOn.addAll(lockWaitDetails());
      commit.countDown();
    } finally {
      startExpiry.countDown();
      commit.countDown();
    }
    List<Throwable> failures = failuresOf(futures);
    log.info("6c expiryBlockedOn={} outcomes={}", expiryBlockedOn, outcomes);

    assertThat(failures).as("예외(교착 등)").isEmpty();
    assertThat(tablesOf(expiryBlockedOn)).as("만료가 기다린 잠금").containsExactly("users");
    assertThat(outcomes).containsExactlyInAnyOrderEntriesOf(Map.of(EXPIRED, 1, PROCESSED, 1));
    assertThat(reservationStatus(c.heldOnA())).isEqualTo("EXPIRED");
    assertThat(slotCounters(c.slotA())).containsExactly(0, 1);
    assertThat(waitlistStatuses(c.userOnB(), c.secondOnB()))
        .containsExactly("SKIPPED_LIMIT", "OFFERED");
    assertThat(successionHeldWaitlistIds(c.slotB())).containsExactly(c.secondOnB());
    assertThat(slotCounters(c.slotB())).containsExactly(0, 0);
    processExpired(latestOfferExpiredEventId(), c.slotA(), c.heldOnA(), c.waitlistOnA());
  }

  /**
   * 사용자 X가 같은 날 슬롯 A(승계 만료된 U 다음)와 슬롯 B(1순위)에 대기한다. A의 OfferExpired와 B의 ReservationCancelled를 동시에
   * 처리하면 X는 한쪽에서만 OFFERED, 다른 쪽에서는 SKIPPED_LIMIT이고 그 슬롯은 다음 순번이 받는다.
   */
  @Test
  @DisplayName("한 사용자가 대기한 두 슬롯의 OfferExpired와 ReservationCancelled를 동시에 처리하면 교착 없이 한쪽만 OFFERED다")
  void crossSlotTwoAssignmentsRace() throws Exception {
    Map<String, Integer> winners = new ConcurrentHashMap<>();
    for (int round = 0; round < RACE_ROUNDS; round++) {
      int day = nextDay++;
      Long slotA = insertSlot(day, 10, 1, 0);
      Long slotB = insertSlot(day, 14, 1, 0);
      Long cancellerB = insertUser();
      Long cancelledOnB = insertConfirmedWithPayment(cancellerB, slotB);
      Succession onA = insertSuccession(insertUser(), slotA, "NOW(6) - INTERVAL 1 SECOND");
      Long sharedUserId = insertUser();
      Long sharedOnA = insertWaitlist(sharedUserId, slotA, 30);
      Long sharedOnB = insertWaitlist(sharedUserId, slotB, 30);
      Long nextOnA = insertWaitlist(insertUser(), slotA, 20);
      Long nextOnB = insertWaitlist(insertUser(), slotB, 20);
      reservationExpiryService.expire(onA.reservationId());
      UUID eventA = latestOfferExpiredEventId();
      UUID eventB = cancel(cancellerB, cancelledOnB);
      Map<String, Integer> outcomes = new ConcurrentHashMap<>();

      List<Throwable> failures =
          race(
              () ->
                  recordProcessed(
                      outcomes,
                      () -> processExpired(eventA, slotA, onA.reservationId(), onA.waitlistId())),
              () -> processCancelledRecording(eventB, slotB, cancelledOnB, outcomes));

      assertThat(failures).as("round %d 예외(교착 등)", round).isEmpty();
      assertThat(outcomes)
          .as("round %d", round)
          .containsExactlyInAnyOrderEntriesOf(Map.of(PROCESSED, 2));
      List<String> shared = waitlistStatuses(sharedOnA, sharedOnB);
      assertThat(shared)
          .as("round %d", round)
          .containsExactlyInAnyOrder("OFFERED", "SKIPPED_LIMIT");
      boolean aWon = shared.get(0).equals("OFFERED");
      assertThat(waitlistStatuses(nextOnA, nextOnB))
          .as("round %d", round)
          .containsExactly(aWon ? "WAITING" : "OFFERED", aWon ? "OFFERED" : "WAITING");
      assertThat(successionHeldWaitlistIds(slotA)).containsExactly(aWon ? sharedOnA : nextOnA);
      assertThat(successionHeldWaitlistIds(slotB)).containsExactly(aWon ? nextOnB : sharedOnB);
      assertThat(slotCounters(slotA)).containsExactly(0, 0);
      assertThat(slotCounters(slotB)).containsExactly(0, 0);
      winners.merge(aWon ? "offerExpired" : "cancelled", 1, Integer::sum);
    }
    log.info("6b cross-slot two assignments race rounds={} winners={}", RACE_ROUNDS, winners);
  }

  // --- 7. OfferExpired 배정 중 새 대기 등록 ---

  @Test
  @DisplayName("OfferExpired 배정이 잠근 뒤 커밋된 새 등록자 차례가 되면 재시도 예외로 전부 롤백하고, 다시 처리하면 새 등록자가 OFFERED다")
  void registerFirstThenOfferExpiredNeedsRetry() throws Exception {
    RegisterCase c = insertRegisterCase();
    Map<String, Integer> outcomes = new ConcurrentHashMap<>();
    CountDownLatch uncommitted = new CountDownLatch(1);
    CountDownLatch commit = new CountDownLatch(1);
    CountDownLatch startAssignment = new CountDownLatch(1);
    List<Future<?>> futures = new ArrayList<>();
    List<Map<String, Object>> assignmentBlockedOn = new ArrayList<>();
    futures.add(
        submitUncommitted(
            uncommitted, commit, () -> registerRecording(c.newcomerId(), c.slotId(), outcomes)));
    futures.add(
        executor.submit(afterLatch(startAssignment, () -> processRegisterCase(c, outcomes))));
    try {
      awaitLatch(uncommitted);
      startAssignment.countDown();
      awaitLockWaits(1);
      assignmentBlockedOn.addAll(lockWaitDetails());
      commit.countDown();
    } finally {
      startAssignment.countDown();
      commit.countDown();
    }
    List<Throwable> failures = failuresOf(futures);
    log.info("7a assignmentBlockedOn={} outcomes={}", assignmentBlockedOn, outcomes);

    assertThat(failures).as("예외(교착 등)").isEmpty();
    assertThat(tablesOf(assignmentBlockedOn)).as("배정이 기다린 잠금").containsExactly("slot");
    assertThat(outcomes).containsExactlyInAnyOrderEntriesOf(Map.of(REGISTERED, 1, RETRY_NEEDED, 1));
    Long newcomer = waitlistIdOf(c.newcomerId(), c.slotId());
    // 건너뛰기까지 모두 롤백됐다
    assertThat(inboxCount(c.eventId())).isZero();
    assertThat(waitlistStatuses(c.first(), newcomer)).containsExactly("WAITING", "WAITING");
    assertThat(slotCounters(c.slotId())).containsExactly(0, 1);
    assertThat(eventHistoryCount(c.eventId())).as("만료 이력 2행만").isEqualTo(2);

    // Kafka 재시도에 해당하는 다음 시도
    processRegisterCase(c, outcomes);

    assertThat(outcomes.get(PROCESSED)).isEqualTo(1);
    assertThat(inboxCount(c.eventId())).isEqualTo(1);
    assertThat(waitlistStatuses(c.first(), newcomer)).containsExactly("SKIPPED_LIMIT", "OFFERED");
    assertThat(successionHeldWaitlistIds(c.slotId())).containsExactly(newcomer);
    assertThat(slotCounters(c.slotId())).containsExactly(0, 0);
    assertThat(notifications())
        .containsExactlyInAnyOrder(
            List.of(c.expiredUserId(), "OFFER_EXPIRED"), List.of(c.newcomerId(), "OFFERED"));
  }

  /**
   * 순서를 고정하지 않는다. 배정이 등록보다 먼저 끝나면 1순위를 건너뛴 뒤 대기자가 없어 자리를 일반 예약으로 열고(#72), 뒤이은 등록은
   * slot 잠금 읽기로 남은 자리를 보고 SLOT_AVAILABLE로 거절된다(개방 경로). 등록이 배정의 스냅샷 전에 커밋되면 새 등록자를 미리 잠가 바로
   * OFFERED, 그 사이에 커밋되면 재시도 예외 뒤 다음 시도에서 OFFERED다(OFFERED 경로).
   */
  @Test
  @DisplayName("같은 슬롯 새 대기 등록과 OfferExpired 배정이 동시에 오면 교착 없이, 재시도가 필요해도 다음 시도에서 끝나고 정합성을 지킨다")
  void registerAndOfferExpiredRace() throws Exception {
    Map<String, Integer> paths = new ConcurrentHashMap<>();
    for (int round = 0; round < RACE_ROUNDS; round++) {
      RegisterCase c = insertRegisterCase();
      Map<String, Integer> outcomes = new ConcurrentHashMap<>();

      List<Throwable> failures =
          race(
              () -> registerRecording(c.newcomerId(), c.slotId(), outcomes),
              () -> processRegisterCase(c, outcomes));
      assertThat(failures).as("round %d 예외(교착 등)", round).isEmpty();
      if (!outcomes.containsKey(REGISTERED)) {
        // 개방 경로: 배정이 먼저 끝나 자리를 열었고, 등록은 남은 자리를 보고 거절됐다
        assertThat(outcomes)
            .as("round %d 개방 경로 %s", round, outcomes)
            .containsExactlyInAnyOrderEntriesOf(Map.of(SLOT_AVAILABLE, 1, PROCESSED, 1));
        assertThat(inboxCount(c.eventId())).isEqualTo(1);
        assertThat(waitlistStatuses(c.first())).containsExactly("SKIPPED_LIMIT");
        assertThat(
                count(
                    "SELECT COUNT(*) FROM waitlist WHERE user_id = ? AND slot_id = ?",
                    c.newcomerId(),
                    c.slotId()))
            .as("round %d 새 등록자 대기 행", round)
            .isZero();
        assertThat(successionHeldWaitlistIds(c.slotId())).isEmpty();
        assertThat(slotCounters(c.slotId())).as("round %d", round).containsExactly(1, 0);
        paths.merge("opened-before-register", 1, Integer::sum);
        continue;
      }
      assertThat(outcomes.get(REGISTERED)).as("round %d 등록 %s", round, outcomes).isEqualTo(1);
      boolean retried = outcomes.containsKey(RETRY_NEEDED);
      if (retried) {
        // Kafka 재시도에 해당하는 다음 시도
        processRegisterCase(c, outcomes);
      }
      assertThat(outcomes.get(PROCESSED)).as("round %d 처리 %s", round, outcomes).isEqualTo(1);
      assertThat(inboxCount(c.eventId())).isEqualTo(1);

      Long newcomer = waitlistIdOf(c.newcomerId(), c.slotId());
      List<String> statuses = waitlistStatuses(c.first(), newcomer);
      assertThat(statuses.get(0)).as("round %d 1순위", round).isEqualTo("SKIPPED_LIMIT");
      // OFFERED 경로: 등록이 성공했으면 자리가 열리기 전에 들어온 것이라 새 등록자가 배정받는다
      assertThat(statuses.get(1)).as("round %d 새 등록자", round).isEqualTo("OFFERED");
      assertThat(successionHeldWaitlistIds(c.slotId())).containsExactly(newcomer);
      assertThat(slotCounters(c.slotId())).as("round %d", round).containsExactly(0, 0);
      paths.merge(retried ? "offered-after-retry" : "offered", 1, Integer::sum);
    }
    log.info("7b register/offer-expired race rounds={} paths={}", RACE_ROUNDS, paths);
  }

  // --- 경우별 준비와 확인 ---

  /** 승계 HELD 1건(예약자 U)과 그 슬롯의 다음 순번 대기 1건. paymentId는 지연 결제 경우에만 있다. */
  private record PayCase(
      Long slotId,
      Long userId,
      Long reservationId,
      Long waitlistId,
      Long nextUserId,
      Long next,
      Long paymentId) {}

  /** 기한이 DEADLINE인 승계 HELD. 결제 세션(BEFORE_DEADLINE)에서는 기한 전, 만료 세션(AT_DEADLINE)에서는 기한 정각이다. */
  private PayCase insertPayCase() {
    return insertSuccessionCase(DEADLINE_SQL);
  }

  /** 기한이 이미 지난 승계 HELD. */
  private PayCase insertExpiredCase() {
    return insertSuccessionCase("NOW(6) - INTERVAL 1 SECOND");
  }

  private PayCase insertSuccessionCase(String expiresAtSql) {
    Long slotId = insertSlot(nextDay++, 10, 1, 0);
    Long userId = insertUser();
    Succession s = insertSuccession(userId, slotId, expiresAtSql);
    Long nextUserId = insertUser();
    Long next = insertWaitlist(nextUserId, slotId, 20);
    return new PayCase(slotId, userId, s.reservationId(), s.waitlistId(), nextUserId, next, null);
  }

  /** 실제 DELAY 결제로 PENDING을 만든 뒤 기한을 DEADLINE, PG 응답 시각을 그 전으로 옮긴다. */
  private PayCase insertDelayedCase() {
    Long slotId = insertSlot(nextDay++, 10, 1, 0);
    Long userId = insertUser();
    Succession s = insertSuccession(userId, slotId, "NOW(6) + INTERVAL 10 MINUTE");
    Long nextUserId = insertUser();
    Long next = insertWaitlist(nextUserId, slotId, 20);
    Long paymentId =
        paymentService
            .pay(
                userId,
                s.reservationId(),
                new CreatePaymentRequest("DELAY", UUID.randomUUID().toString()))
            .paymentId();
    jdbcTemplate.update(
        "UPDATE reservation SET expires_at = " + DEADLINE_SQL + " WHERE id = ?", s.reservationId());
    jdbcTemplate.update(
        "UPDATE payment SET pg_respond_at = FROM_UNIXTIME(?) WHERE id = ?",
        BEFORE_DEADLINE - 1,
        paymentId);
    return new PayCase(
        slotId, userId, s.reservationId(), s.waitlistId(), nextUserId, next, paymentId);
  }

  private void pay(PayCase c, Map<String, Integer> outcomes) {
    recordOutcome(
        outcomes,
        PAID,
        () ->
            atTimestamp(
                BEFORE_DEADLINE,
                () ->
                    paymentService.pay(
                        c.userId(),
                        c.reservationId(),
                        new CreatePaymentRequest("APPROVE", UUID.randomUUID().toString()))));
  }

  private void processDelayed(PayCase c, Map<String, Integer> outcomes) {
    recordOutcome(
        outcomes,
        DELAYED_DONE,
        () -> atTimestamp(BEFORE_DEADLINE, () -> delayedPaymentService.process(c.paymentId())));
  }

  private void expireAtDeadline(PayCase c, Map<String, Integer> outcomes) {
    recordOutcome(
        outcomes,
        EXPIRED,
        () -> atTimestamp(AT_DEADLINE, () -> reservationExpiryService.expire(c.reservationId())));
  }

  /** 결제가 이겼다. 승계 예약 CONFIRMED, 대기 ASSIGNED, 결제 승인, 만료 흔적 없음. */
  private void assertApproved(PayCase c, String paymentStatus, int historyCount) {
    assertThat(reservationStatus(c.reservationId())).isEqualTo("CONFIRMED");
    assertThat(waitlistStatuses(c.waitlistId(), c.next())).containsExactly("ASSIGNED", "WAITING");
    assertThat(
            jdbcTemplate.queryForList(
                "SELECT status FROM payment WHERE reservation_id = ?",
                String.class,
                c.reservationId()))
        .containsExactly(paymentStatus);
    assertThat(slotCounters(c.slotId())).containsExactly(0, 0);
    assertThat(offerExpiredOutboxCount(c.reservationId())).as("OfferExpired outbox").isZero();
    assertThat(notificationsOf(c.userId(), c.nextUserId())).isEmpty();
    assertThat(historyCountOf(c)).isEqualTo(historyCount);
    assertThat(
            count(
                "SELECT COUNT(*) FROM status_history WHERE to_status IN ('EXPIRED', 'OFFER_EXPIRED') "
                    + "AND ((target_type = 'RESERVATION' AND target_id = ?) "
                    + "OR (target_type = 'WAITLIST' AND target_id = ?))",
                c.reservationId(),
                c.waitlistId()))
        .as("만료 이력")
        .isZero();
  }

  /** 만료가 이겼다. 예약 EXPIRED(TIMEOUT), 대기 OFFER_EXPIRED, pending +1, OfferExpired 1행, OFFER_EXPIRED 알림. */
  private void assertExpired(PayCase c, List<String> otherNotifications, int historyCount) {
    assertThat(reservationStatus(c.reservationId())).isEqualTo("EXPIRED");
    assertThat(
            jdbcTemplate.queryForObject(
                "SELECT close_reason FROM reservation WHERE id = ?",
                String.class,
                c.reservationId()))
        .isEqualTo("TIMEOUT");
    assertThat(waitlistStatuses(c.waitlistId(), c.next()))
        .containsExactly("OFFER_EXPIRED", "WAITING");
    assertThat(slotCounters(c.slotId())).containsExactly(0, 1);
    assertThat(offerExpiredOutboxCount(c.reservationId())).as("OfferExpired outbox").isEqualTo(1);
    UUID eventId = latestOfferExpiredEventId();
    assertThat(
            jdbcTemplate.queryForList(
                "SELECT CONCAT(target_type, ':', to_status, ':', reason) FROM status_history "
                    + "WHERE event_id = ? ORDER BY id",
                String.class,
                eventId.toString()))
        .containsExactlyInAnyOrder("RESERVATION:EXPIRED:TIMEOUT", "WAITLIST:OFFER_EXPIRED:TIMEOUT");
    List<List<Object>> expected = new ArrayList<>();
    expected.add(List.of(c.userId(), "OFFER_EXPIRED"));
    otherNotifications.forEach(type -> expected.add(List.of(c.userId(), type)));
    assertThat(notificationsOf(c.userId(), c.nextUserId()))
        .containsExactlyInAnyOrderElementsOf(expected);
    assertThat(historyCountOf(c)).isEqualTo(historyCount);
  }

  private void assertRefunded(PayCase c) {
    assertThat(
            jdbcTemplate.queryForObject(
                "SELECT CONCAT(status, ':', refund_reason) FROM payment WHERE id = ?",
                String.class,
                c.paymentId()))
        .isEqualTo("REFUNDED:LATE_APPROVAL");
  }

  /** 만료 뒤 OfferExpired를 처리하면 다음 순번이 OFFERED, 승계 대기 자리 0이다 (누락 배정 0건). */
  private void assertNextOfferedAfterEvent(PayCase c) {
    processExpired(latestOfferExpiredEventId(), c.slotId(), c.reservationId(), c.waitlistId());
    assertThat(waitlistStatuses(c.waitlistId(), c.next()))
        .containsExactly("OFFER_EXPIRED", "OFFERED");
    assertThat(successionHeldWaitlistIds(c.slotId())).containsExactly(c.next());
    assertThat(slotCounters(c.slotId())).containsExactly(0, 0);
  }

  private void assertOfferedOnceAfterEvent(PayCase c, UUID eventId) {
    assertThat(inboxCount(eventId)).isEqualTo(1);
    assertThat(waitlistStatuses(c.waitlistId(), c.next()))
        .containsExactly("OFFER_EXPIRED", "OFFERED");
    assertThat(successionHeldWaitlistIds(c.slotId())).containsExactly(c.next());
    assertThat(slotCounters(c.slotId())).containsExactly(0, 0);
    assertThat(eventHistoryCount(eventId)).as("만료 2 + 배정 2").isEqualTo(4);
    assertThat(notificationsOf(c.userId(), c.nextUserId()))
        .containsExactlyInAnyOrder(
            List.of(c.userId(), "OFFER_EXPIRED"), List.of(c.nextUserId(), "OFFERED"));
  }

  /** 정원 2 슬롯: 기한 지난 승계 HELD 1건을 만료하고 확정 1건을 취소해 승계 대기 자리 2, 이벤트 2건. 대기 1·2·3순위. */
  private record TwoEventCase(
      Long slotId,
      Long expiredUserId,
      Succession expired,
      UUID expiredEventId,
      Long cancellerId,
      Long cancelledId,
      UUID cancelledEventId,
      Long firstUserId,
      Long secondUserId,
      Long first,
      Long second,
      Long third) {}

  private TwoEventCase insertTwoEventCase() {
    Long slotId = insertSlot(nextDay++, 10, 2, 0);
    Long cancellerId = insertUser();
    Long cancelledId = insertConfirmedWithPayment(cancellerId, slotId);
    Long expiredUserId = insertUser();
    Succession expired = insertSuccession(expiredUserId, slotId, "NOW(6) - INTERVAL 1 SECOND");
    Long firstUserId = insertUser();
    Long secondUserId = insertUser();
    Long first = insertWaitlist(firstUserId, slotId, 30);
    Long second = insertWaitlist(secondUserId, slotId, 20);
    Long third = insertWaitlist(insertUser(), slotId, 10);
    reservationExpiryService.expire(expired.reservationId());
    UUID expiredEventId = latestOfferExpiredEventId();
    UUID cancelledEventId = cancel(cancellerId, cancelledId);
    assertThat(slotCounters(slotId)).containsExactly(0, 2);
    return new TwoEventCase(
        slotId,
        expiredUserId,
        expired,
        expiredEventId,
        cancellerId,
        cancelledId,
        cancelledEventId,
        firstUserId,
        secondUserId,
        first,
        second,
        third);
  }

  private void processTwoEventExpired(TwoEventCase c, Map<String, Integer> outcomes) {
    recordProcessed(
        outcomes,
        () ->
            processExpired(
                c.expiredEventId(),
                c.slotId(),
                c.expired().reservationId(),
                c.expired().waitlistId()));
  }

  private void processTwoEventCancelled(TwoEventCase c, Map<String, Integer> outcomes) {
    processCancelledRecording(c.cancelledEventId(), c.slotId(), c.cancelledId(), outcomes);
  }

  private void assertTwoEventCaseAssigned(TwoEventCase c) {
    assertThat(waitlistStatuses(c.expired().waitlistId(), c.first(), c.second(), c.third()))
        .containsExactly("OFFER_EXPIRED", "OFFERED", "OFFERED", "WAITING");
    assertThat(successionHeldWaitlistIds(c.slotId()))
        .containsExactlyInAnyOrder(c.first(), c.second());
    assertThat(slotCounters(c.slotId())).containsExactly(0, 0);
    assertThat(inboxCount(c.expiredEventId())).isEqualTo(1);
    assertThat(inboxCount(c.cancelledEventId())).isEqualTo(1);
    assertThat(
            notificationsOf(c.expiredUserId(), c.firstUserId(), c.secondUserId(), c.cancellerId()))
        .containsExactlyInAnyOrder(
            List.of(c.expiredUserId(), "OFFER_EXPIRED"),
            List.of(c.firstUserId(), "OFFERED"),
            List.of(c.secondUserId(), "OFFERED"),
            List.of(c.cancellerId(), "HANDED_OVER"));
  }

  /** 같은 날 슬롯 A(U의 기한 지난 승계 HELD, 대기자 없음)와 슬롯 B(확정 취소 이벤트, U 1순위·다른 사람 2순위). */
  private record CrossSlotCase(
      Long slotA,
      Long slotB,
      Long heldOnA,
      Long waitlistOnA,
      Long cancelledOnB,
      UUID eventOnB,
      Long userOnB,
      Long secondOnB) {}

  private CrossSlotCase insertCrossSlotCase() {
    int day = nextDay++;
    Long slotA = insertSlot(day, 10, 1, 0);
    Long slotB = insertSlot(day, 14, 1, 0);
    Long cancellerB = insertUser();
    Long cancelledOnB = insertConfirmedWithPayment(cancellerB, slotB);
    Long userId = insertUser();
    Succession onA = insertSuccession(userId, slotA, "NOW(6) - INTERVAL 1 SECOND");
    Long userOnB = insertWaitlist(userId, slotB, 30);
    Long secondOnB = insertWaitlist(insertUser(), slotB, 20);
    UUID eventOnB = cancel(cancellerB, cancelledOnB);
    return new CrossSlotCase(
        slotA,
        slotB,
        onA.reservationId(),
        onA.waitlistId(),
        cancelledOnB,
        eventOnB,
        userOnB,
        secondOnB);
  }

  /** 기한 지난 승계 HELD를 만료해 OfferExpired를 만든 슬롯. 1순위는 같은 날 확정 예약이 있어 SKIPPED_LIMIT가 된다. */
  private record RegisterCase(
      Long slotId,
      Long expiredUserId,
      Succession expired,
      UUID eventId,
      Long first,
      Long newcomerId) {}

  private RegisterCase insertRegisterCase() {
    int day = nextDay++;
    Long slotId = insertSlot(day, 10, 1, 0);
    Long expiredUserId = insertUser();
    Succession expired = insertSuccession(expiredUserId, slotId, "NOW(6) - INTERVAL 1 SECOND");
    Long firstUserId = insertUser();
    insertReservation(firstUserId, insertSlot(day, 14, 1, 0), "CONFIRMED");
    Long first = insertWaitlist(firstUserId, slotId, 10);
    Long newcomerId = insertUser();
    reservationExpiryService.expire(expired.reservationId());
    UUID eventId = latestOfferExpiredEventId();
    return new RegisterCase(slotId, expiredUserId, expired, eventId, first, newcomerId);
  }

  private void processRegisterCase(RegisterCase c, Map<String, Integer> outcomes) {
    recordProcessed(
        outcomes,
        () ->
            processExpired(
                c.eventId(), c.slotId(), c.expired().reservationId(), c.expired().waitlistId()));
  }

  // --- 실행 ---

  private UUID expire(PayCase c) {
    reservationExpiryService.expire(c.reservationId());
    return latestOfferExpiredEventId();
  }

  private void processExpired(UUID eventId, Long slotId, Long reservationId, Long waitlistId) {
    inboxService.process(
        new ReceivedEvent(eventId, slotId, new OfferExpiredPayload(reservationId, waitlistId)));
  }

  private void processExpiredRecording(UUID eventId, PayCase c, Map<String, Integer> outcomes) {
    recordProcessed(
        outcomes, () -> processExpired(eventId, c.slotId(), c.reservationId(), c.waitlistId()));
  }

  private void processCancelledRecording(
      UUID eventId, Long slotId, Long cancelledReservationId, Map<String, Integer> outcomes) {
    recordProcessed(
        outcomes,
        () ->
            inboxService.process(
                new ReceivedEvent(
                    eventId, slotId, new ReservationCancelledPayload(cancelledReservationId))));
  }

  /** 배정을 처리하고 결과를 센다. 잠그지 못한 사람이 1순위면 RETRY_NEEDED다. 그 밖의 예외는 그대로 던진다. */
  private static void recordProcessed(Map<String, Integer> outcomes, Runnable work) {
    try {
      work.run();
      outcomes.merge(PROCESSED, 1, Integer::sum);
    } catch (RuntimeException e) {
      if (e.getMessage() == null || !e.getMessage().contains(NOT_LOCKED_MESSAGE)) {
        throw e;
      }
      outcomes.merge(RETRY_NEEDED, 1, Integer::sum);
    }
  }

  private void registerRecording(Long userId, Long slotId, Map<String, Integer> outcomes) {
    recordOutcome(outcomes, REGISTERED, () -> waitlistService.register(userId, slotId));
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

  /**
   * work를 바깥 트랜잭션 안에서 실행하고, 끝나면 uncommitted를 열고 commit이 열릴 때까지 커밋하지 않는다. 서비스의 @Transactional은
   * REQUIRED라 바깥 트랜잭션에 합류한다.
   */
  private Future<?> submitUncommitted(
      CountDownLatch uncommitted, CountDownLatch commit, Runnable work) {
    return executor.submit(
        () -> {
          transactionTemplate.executeWithoutResult(
              status -> {
                try {
                  work.run();
                } finally {
                  uncommitted.countDown();
                }
                awaitLatch(commit);
              });
          return null;
        });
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

  private List<String> waitlistStatuses(Long... ids) {
    return Arrays.stream(ids)
        .map(
            id ->
                jdbcTemplate.queryForObject(
                    "SELECT status FROM waitlist WHERE id = ?", String.class, id))
        .toList();
  }

  private Long waitlistIdOf(Long userId, Long slotId) {
    return jdbcTemplate.queryForObject(
        "SELECT id FROM waitlist WHERE user_id = ? AND slot_id = ?", Long.class, userId, slotId);
  }

  private List<Long> successionHeldWaitlistIds(Long slotId) {
    return jdbcTemplate.queryForList(
        "SELECT waitlist_id FROM reservation "
            + "WHERE slot_id = ? AND type = 'SUCCESSION' AND status = 'HELD'",
        Long.class,
        slotId);
  }

  private String reservationStatus(Long reservationId) {
    return jdbcTemplate.queryForObject(
        "SELECT status FROM reservation WHERE id = ?", String.class, reservationId);
  }

  /** [user_id, type] */
  private List<List<Object>> notifications() {
    return jdbcTemplate.query(
        "SELECT user_id, type FROM notification ORDER BY id",
        (rs, rowNum) -> List.of(rs.getLong(1), rs.getString(2)));
  }

  /** 이 사용자들이 받은 알림 [user_id, type]. 반복 라운드의 다른 경우 알림은 뺀다. */
  private List<List<Object>> notificationsOf(Long... userIds) {
    List<Long> ids = List.of(userIds);
    return notifications().stream().filter(row -> ids.contains((Long) row.get(0))).toList();
  }

  /** 이 경우의 예약·대기·결제가 남긴 이력 수. */
  private int historyCountOf(PayCase c) {
    return count(
        "SELECT COUNT(*) FROM status_history WHERE (target_type = 'RESERVATION' AND target_id = ?) "
            + "OR (target_type = 'WAITLIST' AND target_id = ?) "
            + "OR (target_type = 'PAYMENT' AND target_id IN (SELECT id FROM payment WHERE reservation_id = ?))",
        c.reservationId(),
        c.waitlistId(),
        c.reservationId());
  }

  private int eventHistoryCount(UUID eventId) {
    return count("SELECT COUNT(*) FROM status_history WHERE event_id = ?", eventId.toString());
  }

  private int offerExpiredOutboxCount(Long reservationId) {
    return count(
        "SELECT COUNT(*) FROM outbox WHERE event_type = 'OfferExpired' "
            + "AND JSON_EXTRACT(payload, '$.reservationId') = ?",
        reservationId);
  }

  private UUID latestOfferExpiredEventId() {
    return UUID.fromString(
        jdbcTemplate.queryForObject(
            "SELECT event_id FROM outbox WHERE event_type = 'OfferExpired' ORDER BY id DESC LIMIT 1",
            String.class));
  }

  /** [remaining, pending_assignment] */
  private List<Integer> slotCounters(Long slotId) {
    return jdbcTemplate.queryForObject(
        "SELECT remaining, pending_assignment FROM slot WHERE id = ?",
        (rs, rowNum) -> List.of(rs.getInt(1), rs.getInt(2)),
        slotId);
  }

  private int inboxCount(UUID eventId) {
    return count("SELECT COUNT(*) FROM inbox WHERE event_id = ?", eventId.toString());
  }

  private int count(String sql, Object... args) {
    return jdbcTemplate.queryForObject(sql, Integer.class, args);
  }

  // --- 준비 ---

  /** 실제 확정 취소로 승계 대기 자리와 outbox 이벤트를 만들고 eventId를 돌려준다. */
  private UUID cancel(Long userId, Long reservationId) {
    reservationService.cancel(userId, reservationId);
    return UUID.fromString(
        jdbcTemplate.queryForObject(
            "SELECT event_id FROM outbox WHERE event_type = 'ReservationCancelled' ORDER BY id DESC LIMIT 1",
            String.class));
  }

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
    String key = "succ-exp-cc-" + UUID.randomUUID().toString().substring(0, 8);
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

  /** 앞에서 만든 사용자일수록 id가 작다. 배정은 users를 id 오름차순으로 잠근다. */
  private Long insertUser() {
    String email = "succession-exp-cc-" + UUID.randomUUID() + "@example.com";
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

  private Long insertReservation(Long userId, Long slotId, String status) {
    jdbcTemplate.update(
        "INSERT INTO reservation (reservation_no, user_id, slot_id, type, expires_at, status) "
            + "VALUES (?, ?, ?, 'NORMAL', NOW(6) + INTERVAL 10 MINUTE, ?)",
        nextReservationNo(),
        userId,
        slotId,
        status);
    return lastId("reservation");
  }

  private Long insertConfirmedWithPayment(Long userId, Long slotId) {
    Long reservationId = insertReservation(userId, slotId, "CONFIRMED");
    jdbcTemplate.update(
        "INSERT INTO payment (reservation_id, idempotency_key, scenario, amount, status) "
            + "VALUES (?, ?, 'APPROVE', 6000, 'APPROVED')",
        reservationId,
        "succ-exp-cc-" + UUID.randomUUID());
    return reservationId;
  }

  private record Succession(Long reservationId, Long waitlistId) {}

  /** 배정받은 대기(OFFERED)와 그 승계 HELD 예약. 대기는 60초 전에 등록해 다른 대기보다 앞 순번이다. */
  private Succession insertSuccession(Long userId, Long slotId, String expiresAtSql) {
    jdbcTemplate.update(
        "INSERT INTO waitlist (user_id, slot_id, status, offered_at, created_at) "
            + "VALUES (?, ?, 'OFFERED', NOW(6) - INTERVAL 1 MINUTE, NOW(6) - INTERVAL 60 SECOND)",
        userId,
        slotId);
    Long waitlistId = lastId("waitlist");
    jdbcTemplate.update(
        "INSERT INTO reservation (reservation_no, user_id, slot_id, type, waitlist_id, expires_at, status) "
            + "VALUES (?, ?, ?, 'SUCCESSION', ?, %s, 'HELD')".formatted(expiresAtSql),
        nextReservationNo(),
        userId,
        slotId,
        waitlistId);
    return new Succession(lastId("reservation"), waitlistId);
  }

  /** secondsAgo초 전에 등록한 WAITING 대기. 클수록 앞 순번이다. */
  private Long insertWaitlist(Long userId, Long slotId, int secondsAgo) {
    jdbcTemplate.update(
        "INSERT INTO waitlist (user_id, slot_id, status, created_at) "
            + "VALUES (?, ?, 'WAITING', NOW(6) - INTERVAL ? SECOND)",
        userId,
        slotId,
        secondsAgo);
    return lastId("waitlist");
  }

  private String nextReservationNo() {
    return "FP-SEC-%06d".formatted(++sequence);
  }

  private Long lastId(String table) {
    return jdbcTemplate.queryForObject("SELECT MAX(id) FROM " + table, Long.class);
  }
}
