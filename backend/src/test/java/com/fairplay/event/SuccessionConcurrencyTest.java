package com.fairplay.event;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.fairplay.TestcontainersConfiguration;
import com.fairplay.event.payload.ReservationCancelledPayload;
import com.fairplay.global.error.BusinessException;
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
 * 확정 취소 → 대기 1순위 자동 배정(#70)의 동시성 테스트 (adr/70-succession-lock-order.md).
 *
 * <p>배정은 실제 경로({@link InboxService#process} → {@code ReservationCancelledHandler} → {@code
 * SuccessionService})로 돌린다. 취소는 실제 {@link ReservationService#cancel}로 만들어 outbox의 eventId를 쓴다. 순서는
 * sleep이 아니라 latch와 잠금 대기(performance_schema.data_lock_waits)로 고정한다.
 *
 * <ul>
 *   <li>"커밋 전" 상태는 서비스 호출을 바깥 트랜잭션으로 감싸(REQUIRED로 합류) 커밋을 latch로 미룬다.
 *   <li>교착은 각 스레드의 예외와 InnoDB 교착 카운터(INNODB_METRICS lock_deadlocks)로 확인한다.
 *   <li>끝날 때마다 docs/erd.md 정합성 검사 ①~④가 0행인지 본다.
 * </ul>
 *
 * <p>컨텍스트(MySQL·Kafka 컨테이너)를 함께 쓰도록 설정을 WaitlistCancelConcurrencyTest와 똑같이 둔다. Kafka 리스너와 스케줄은
 * 테스트 공통 설정으로 꺼져 있다.
 */
@SpringBootTest(properties = "spring.datasource.hikari.maximum-pool-size=30")
@Import(TestcontainersConfiguration.class)
class SuccessionConcurrencyTest {

  private static final Logger log = LoggerFactory.getLogger(SuccessionConcurrencyTest.class);
  private static final long TIMEOUT_SECONDS = 30;
  private static final Duration TIMEOUT = Duration.ofSeconds(TIMEOUT_SECONDS);
  private static final Duration POLL = Duration.ofMillis(50);
  private static final int RACE_ROUNDS = 10;
  private static final String NOT_LOCKED_MESSAGE = "first waiting user was not locked";

  private static final String PROCESSED = "PROCESSED";
  private static final String HELD = "HELD";
  private static final String CANCELLED = "CANCELLED";
  private static final String REGISTERED = "REGISTERED";
  private static final String EXPIRED = "EXPIRED";
  private static final String RETRY_NEEDED = "RETRY_NEEDED";
  private static final String SLOT_AVAILABLE = "SLOT_AVAILABLE";

  @Autowired InboxService inboxService;
  @Autowired ReservationService reservationService;
  @Autowired WaitlistService waitlistService;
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
    executor = Executors.newFixedThreadPool(4);
    // 카운터가 꺼져 있으면 교착 0 확인이 늘 통과하므로 켜져 있는지 먼저 본다
    assertThat(
            rootJdbcTemplate.queryForObject(
                "SELECT STATUS FROM information_schema.INNODB_METRICS WHERE NAME = 'lock_deadlocks'",
                String.class))
        .isEqualTo("enabled");
    deadlocksBefore = deadlockCount();
  }

  /** 교착 0과 정합성 검사 뒤에, 컨텍스트를 함께 쓰는 다른 테스트가 지울 수 있게 행을 남기지 않는다. */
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

  // --- 1. 동시 취소 2건 ---

  @Test
  @DisplayName("정원 2 슬롯의 확정 2건 취소 이벤트를 동시에 처리하면 교착 없이 1·2순위만 OFFERED, 승계 HELD 2건, 승계 대기 자리 0이다")
  void twoCancelEventsAssignFirstAndSecond() throws Exception {
    int day = nextDay++;
    Long slotId = insertSlot(day, 10, 2, 0);
    Long cancellerA = insertUser();
    Long cancellerB = insertUser();
    Long reservationA = insertConfirmedWithPayment(cancellerA, slotId);
    Long reservationB = insertConfirmedWithPayment(cancellerB, slotId);
    Long firstUserId = insertUser();
    Long secondUserId = insertUser();
    Long first = insertWaitlist(firstUserId, slotId, 30);
    Long second = insertWaitlist(secondUserId, slotId, 20);
    Long third = insertWaitlist(insertUser(), slotId, 10);
    UUID eventA = cancel(cancellerA, reservationA);
    UUID eventB = cancel(cancellerB, reservationB);
    assertThat(slotCounters(slotId)).containsExactly(0, 2);

    Map<String, Integer> outcomes = new ConcurrentHashMap<>();
    CountDownLatch ready = new CountDownLatch(2);
    CountDownLatch start = new CountDownLatch(1);
    List<Future<?>> futures = new ArrayList<>();
    List<Map<String, Object>> blockedOn = new ArrayList<>();
    try {
      futures.add(
          executor.submit(
              startTogether(
                  ready, start, () -> processRecording(eventA, slotId, reservationA, outcomes))));
      futures.add(
          executor.submit(
              startTogether(
                  ready, start, () -> processRecording(eventB, slotId, reservationB, outcomes))));
      assertThat(ready.await(TIMEOUT_SECONDS, TimeUnit.SECONDS)).isTrue();
      // 1순위의 users 행을 먼저 잡아 두 처리가 모두 같은 곳에서 기다리게 한 뒤 놓는다
      transactionTemplate.executeWithoutResult(
          status -> {
            lockUser(firstUserId);
            start.countDown();
            awaitLockWaits(2);
            blockedOn.addAll(lockWaitDetails());
          });
    } finally {
      start.countDown();
    }
    List<Throwable> failures = failuresOf(futures);
    log.info("1 blockedOn={} outcomes={} failures={}", blockedOn, outcomes, failures);

    assertThat(failures).as("처리 쪽 예외(교착 등)").isEmpty();
    assertThat(tablesOf(blockedOn)).as("두 처리가 기다린 잠금").containsExactly("users", "users");
    assertThat(outcomes).containsExactlyInAnyOrderEntriesOf(Map.of(PROCESSED, 2));
    assertThat(waitlistStatuses(first, second, third))
        .containsExactly("OFFERED", "OFFERED", "WAITING");
    assertThat(successionHeldWaitlistIds(slotId)).containsExactlyInAnyOrder(first, second);
    assertThat(slotCounters(slotId)).containsExactly(0, 0);
    assertThat(notifications())
        .containsExactlyInAnyOrder(
            List.of(firstUserId, "OFFERED"),
            List.of(secondUserId, "OFFERED"),
            List.of(cancellerA, "HANDED_OVER"),
            List.of(cancellerB, "HANDED_OVER"));
  }

  // --- 2. 같은 eventId 동시 ---

  @Test
  @DisplayName("같은 eventId를 두 스레드가 동시에 처리하면 나중 처리는 inbox에서 기다렸다가 건너뛰어 배정 1건, 알림 종류별 1건이다")
  void sameEventConcurrentlyAssignsOnce() throws Exception {
    Long slotId = insertSlot(nextDay++, 10, 1, 0);
    Long cancellerId = insertUser();
    Long cancelledId = insertConfirmedWithPayment(cancellerId, slotId);
    Long firstUserId = insertUser();
    Long first = insertWaitlist(firstUserId, slotId, 20);
    Long second = insertWaitlist(insertUser(), slotId, 10);
    UUID eventId = cancel(cancellerId, cancelledId);

    Map<String, Integer> outcomes = new ConcurrentHashMap<>();
    CountDownLatch startFirst = new CountDownLatch(1);
    CountDownLatch startSecond = new CountDownLatch(1);
    List<Future<?>> futures = new ArrayList<>();
    List<Map<String, Object>> firstBlockedOn = new ArrayList<>();
    List<Map<String, Object>> bothBlockedOn = new ArrayList<>();
    futures.add(
        executor.submit(
            afterLatch(
                startFirst, () -> processRecording(eventId, slotId, cancelledId, outcomes))));
    futures.add(
        executor.submit(
            afterLatch(
                startSecond, () -> processRecording(eventId, slotId, cancelledId, outcomes))));
    try {
      transactionTemplate.executeWithoutResult(
          status -> {
            lockUser(firstUserId);
            startFirst.countDown();
            awaitLockWaits(1);
            firstBlockedOn.addAll(lockWaitDetails());
            startSecond.countDown();
            awaitLockWaits(2);
            bothBlockedOn.addAll(lockWaitDetails());
          });
    } finally {
      startFirst.countDown();
      startSecond.countDown();
    }
    List<Throwable> failures = failuresOf(futures);
    log.info(
        "2 firstBlockedOn={} bothBlockedOn={} outcomes={} failures={}",
        firstBlockedOn,
        bothBlockedOn,
        outcomes,
        failures);

    assertThat(failures).as("처리 쪽 예외(교착 등)").isEmpty();
    assertThat(tablesOf(firstBlockedOn)).as("먼저 처리가 기다린 잠금").containsExactly("users");
    assertThat(tablesOf(bothBlockedOn))
        .as("먼저 처리(users)와 나중 처리(inbox)가 기다린 잠금")
        .containsExactlyInAnyOrder("users", "inbox");
    assertThat(outcomes).containsExactlyInAnyOrderEntriesOf(Map.of(PROCESSED, 2));
    assertThat(inboxCount(eventId)).isEqualTo(1);
    assertThat(waitlistStatuses(first, second)).containsExactly("OFFERED", "WAITING");
    assertThat(successionHeldWaitlistIds(slotId)).containsExactly(first);
    assertThat(slotCounters(slotId)).containsExactly(0, 0);
    assertThat(eventHistoryCount(eventId)).isEqualTo(2);
    assertThat(notifications())
        .containsExactlyInAnyOrder(
            List.of(firstUserId, "OFFERED"), List.of(cancellerId, "HANDED_OVER"));
  }

  // --- 3. 1순위가 같은 날 다른 슬롯을 동시에 hold ---

  @Test
  @DisplayName(
      "1순위의 같은 날 다른 슬롯 hold가 커밋 전이면 배정은 users에서 기다렸다가 1순위를 SKIPPED_LIMIT로 넘기고 2순위가 OFFERED다")
  void holdFirstThenAssignmentSkipsFirst() throws Exception {
    SameDayHoldCase c = insertSameDayHoldCase();
    Map<String, Integer> outcomes = new ConcurrentHashMap<>();
    CountDownLatch uncommitted = new CountDownLatch(1);
    CountDownLatch commit = new CountDownLatch(1);
    CountDownLatch startAssignment = new CountDownLatch(1);
    List<Future<?>> futures = new ArrayList<>();
    List<Map<String, Object>> assignmentBlockedOn = new ArrayList<>();
    futures.add(
        submitUncommitted(
            uncommitted, commit, () -> holdRecording(c.firstUserId(), c.otherSlotId(), outcomes)));
    futures.add(executor.submit(afterLatch(startAssignment, () -> process(c, outcomes))));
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
    log.info("3a assignmentBlockedOn={} outcomes={}", assignmentBlockedOn, outcomes);

    assertThat(failures).as("예외(교착 등)").isEmpty();
    assertThat(tablesOf(assignmentBlockedOn)).as("배정이 기다린 잠금").containsExactly("users");
    assertThat(outcomes).containsExactlyInAnyOrderEntriesOf(Map.of(HELD, 1, PROCESSED, 1));
    assertSkippedFirstAndOfferedSecond(c);
  }

  @Test
  @DisplayName("배정이 커밋 전이면 1순위의 같은 날 다른 슬롯 hold는 users에서 기다렸다가 DAILY_LIMIT_EXCEEDED다")
  void assignmentFirstThenHoldIsRejected() throws Exception {
    SameDayHoldCase c = insertSameDayHoldCase();
    Map<String, Integer> outcomes = new ConcurrentHashMap<>();
    CountDownLatch uncommitted = new CountDownLatch(1);
    CountDownLatch commit = new CountDownLatch(1);
    CountDownLatch startHold = new CountDownLatch(1);
    List<Future<?>> futures = new ArrayList<>();
    List<Map<String, Object>> holdBlockedOn = new ArrayList<>();
    futures.add(submitUncommitted(uncommitted, commit, () -> process(c, outcomes)));
    futures.add(
        executor.submit(
            afterLatch(
                startHold, () -> holdRecording(c.firstUserId(), c.otherSlotId(), outcomes))));
    try {
      awaitLatch(uncommitted);
      startHold.countDown();
      awaitLockWaits(1);
      holdBlockedOn.addAll(lockWaitDetails());
      commit.countDown();
    } finally {
      startHold.countDown();
      commit.countDown();
    }
    List<Throwable> failures = failuresOf(futures);
    log.info("3b holdBlockedOn={} outcomes={}", holdBlockedOn, outcomes);

    assertThat(failures).as("예외(교착 등)").isEmpty();
    assertThat(tablesOf(holdBlockedOn)).as("hold가 기다린 잠금").containsExactly("users");
    assertThat(outcomes)
        .containsExactlyInAnyOrderEntriesOf(Map.of(PROCESSED, 1, "DAILY_LIMIT_EXCEEDED", 1));
    assertOfferedFirst(c);
    assertThat(slotCounters(c.otherSlotId())).containsExactly(1, 0);
  }

  @Test
  @DisplayName("1순위의 같은 날 다른 슬롯 hold와 배정이 동시에 오면 교착 없이 어느 쪽이 이겨도 1인 한도를 지킨다")
  void holdAndAssignmentRaceKeepsDailyLimit() throws Exception {
    Map<String, Integer> winners = new ConcurrentHashMap<>();
    for (int round = 0; round < RACE_ROUNDS; round++) {
      SameDayHoldCase c = insertSameDayHoldCase();
      Map<String, Integer> outcomes = new ConcurrentHashMap<>();
      List<Throwable> failures =
          race(
              () -> holdRecording(c.firstUserId(), c.otherSlotId(), outcomes),
              () -> process(c, outcomes));

      assertThat(failures).as("round %d 예외(교착 등)", round).isEmpty();
      if (outcomes.containsKey(HELD)) {
        assertThat(outcomes).as("round %d", round).containsOnlyKeys(HELD, PROCESSED);
        assertSkippedFirstAndOfferedSecond(c);
        winners.merge("hold", 1, Integer::sum);
      } else {
        assertThat(outcomes)
            .as("round %d", round)
            .containsOnlyKeys(PROCESSED, "DAILY_LIMIT_EXCEEDED");
        assertOfferedFirst(c);
        winners.merge("assignment", 1, Integer::sum);
      }
    }
    log.info("3c hold/assignment race rounds={} winners={}", RACE_ROUNDS, winners);
  }

  // --- 4·5. 1순위 대기 취소 ---

  @Test
  @DisplayName("1순위의 대기 취소가 커밋 전이면 배정은 users에서 기다렸다가 같은 트랜잭션에서 2순위를 OFFERED로 고른다")
  void waitlistCancelFirstThenAssignmentPicksSecond() throws Exception {
    Long slotId = insertSlot(nextDay++, 10, 1, 0);
    Long cancellerId = insertUser();
    Long cancelledId = insertConfirmedWithPayment(cancellerId, slotId);
    Long firstUserId = insertUser();
    Long first = insertWaitlist(firstUserId, slotId, 30);
    Long secondUserId = insertUser();
    Long second = insertWaitlist(secondUserId, slotId, 20);
    Long third = insertWaitlist(insertUser(), slotId, 10);
    UUID eventId = cancel(cancellerId, cancelledId);

    Map<String, Integer> outcomes = new ConcurrentHashMap<>();
    CountDownLatch uncommitted = new CountDownLatch(1);
    CountDownLatch commit = new CountDownLatch(1);
    CountDownLatch startAssignment = new CountDownLatch(1);
    List<Future<?>> futures = new ArrayList<>();
    List<Map<String, Object>> assignmentBlockedOn = new ArrayList<>();
    futures.add(
        submitUncommitted(
            uncommitted, commit, () -> cancelWaitlistRecording(firstUserId, first, outcomes)));
    futures.add(
        executor.submit(
            afterLatch(
                startAssignment, () -> processRecording(eventId, slotId, cancelledId, outcomes))));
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
    log.info("4 assignmentBlockedOn={} outcomes={}", assignmentBlockedOn, outcomes);

    assertThat(failures).as("예외(교착 등)").isEmpty();
    assertThat(tablesOf(assignmentBlockedOn)).as("배정이 기다린 잠금").containsExactly("users");
    // 재시도 예외 없이 한 번에 처리된다
    assertThat(outcomes).containsExactlyInAnyOrderEntriesOf(Map.of(CANCELLED, 1, PROCESSED, 1));
    assertThat(waitlistStatuses(first, second, third))
        .containsExactly("CANCELLED", "OFFERED", "WAITING");
    assertThat(successionHeldWaitlistIds(slotId)).containsExactly(second);
    assertThat(slotCounters(slotId)).containsExactly(0, 0);
    assertThat(notifications())
        .containsExactlyInAnyOrder(
            List.of(secondUserId, "OFFERED"), List.of(cancellerId, "HANDED_OVER"));
  }

  /**
   * 배정을 users·slot 잠금 뒤, 1순위 잠금 조회 직전에 세운다. 테스트가 1순위 대기 행을 먼저 잠가 두면 배정은 users·slot을 쥔 채
   * findFirstWaitingForUpdate에서 기다린다. 그 사이 1순위가 대기를 취소한다.
   */
  @Test
  @DisplayName(
      "배정이 users·slot을 잡은 사이 1순위가 대기를 취소하면 교착 없이 취소는 users에서 기다렸다가 INVALID_STATE이고 1순위가 OFFERED다")
  void assignmentLocksFirstThenWaitlistCancelIsRejected() throws Exception {
    Long slotId = insertSlot(nextDay++, 10, 1, 0);
    Long cancellerId = insertUser();
    Long cancelledId = insertConfirmedWithPayment(cancellerId, slotId);
    Long firstUserId = insertUser();
    Long first = insertWaitlist(firstUserId, slotId, 20);
    Long second = insertWaitlist(insertUser(), slotId, 10);
    UUID eventId = cancel(cancellerId, cancelledId);

    Map<String, Integer> outcomes = new ConcurrentHashMap<>();
    CountDownLatch startAssignment = new CountDownLatch(1);
    CountDownLatch startCancel = new CountDownLatch(1);
    List<Future<?>> futures = new ArrayList<>();
    List<Map<String, Object>> assignmentBlockedOn = new ArrayList<>();
    List<Map<String, Object>> assignmentHeld = new ArrayList<>();
    List<Map<String, Object>> bothBlockedOn = new ArrayList<>();
    futures.add(
        executor.submit(
            afterLatch(
                startAssignment, () -> processRecording(eventId, slotId, cancelledId, outcomes))));
    futures.add(
        executor.submit(
            afterLatch(startCancel, () -> cancelWaitlistRecording(firstUserId, first, outcomes))));
    try {
      transactionTemplate.executeWithoutResult(
          status -> {
            jdbcTemplate.queryForObject(
                "SELECT id FROM waitlist WHERE id = ? FOR UPDATE", Long.class, first);
            startAssignment.countDown();
            awaitLockWaits(1);
            assignmentBlockedOn.addAll(lockWaitDetails());
            assignmentHeld.addAll(heldExclusiveLocks());
            startCancel.countDown();
            awaitLockWaits(2);
            bothBlockedOn.addAll(lockWaitDetails());
          });
    } finally {
      startAssignment.countDown();
      startCancel.countDown();
    }
    List<Throwable> failures = failuresOf(futures);
    log.info(
        "5 assignmentBlockedOn={} assignmentHeld={} bothBlockedOn={} outcomes={}",
        assignmentBlockedOn,
        assignmentHeld,
        bothBlockedOn,
        outcomes);

    assertThat(failures).as("예외(교착 등)").isEmpty();
    assertThat(tablesOf(assignmentBlockedOn))
        .as("배정이 기다린 잠금 (테스트가 잡은 대기 행)")
        .containsExactly("waitlist");
    assertThat(tablesOf(assignmentHeld)).as("기다리는 동안 배정이 쥔 X 잠금").contains("users", "slot");
    assertThat(tablesOf(bothBlockedOn))
        .as("배정(대기 행)과 취소(users)가 기다린 잠금")
        .containsExactlyInAnyOrder("waitlist", "users");
    assertThat(outcomes)
        .containsExactlyInAnyOrderEntriesOf(Map.of(PROCESSED, 1, "INVALID_STATE", 1));
    assertThat(waitlistStatuses(first, second)).containsExactly("OFFERED", "WAITING");
    assertThat(successionHeldWaitlistIds(slotId)).containsExactly(first);
    assertThat(slotCounters(slotId)).containsExactly(0, 0);
  }

  // --- 6. 취소한 사람이 같은 슬롯을 다시 hold ---

  @Test
  @DisplayName("배정이 커밋 전이면 취소한 사람의 같은 슬롯 재hold는 users에서 기다렸다가 교착 없이 SLOT_FULL이다")
  void assignmentFirstThenCancellerReHoldIsSlotFull() throws Exception {
    ReHoldCase c = insertReHoldCase();
    Map<String, Integer> outcomes = new ConcurrentHashMap<>();
    CountDownLatch uncommitted = new CountDownLatch(1);
    CountDownLatch commit = new CountDownLatch(1);
    CountDownLatch startHold = new CountDownLatch(1);
    List<Future<?>> futures = new ArrayList<>();
    List<Map<String, Object>> holdBlockedOn = new ArrayList<>();
    futures.add(submitUncommitted(uncommitted, commit, () -> process(c, outcomes)));
    futures.add(
        executor.submit(
            afterLatch(startHold, () -> holdRecording(c.cancellerId(), c.slotId(), outcomes))));
    try {
      awaitLatch(uncommitted);
      startHold.countDown();
      awaitLockWaits(1);
      holdBlockedOn.addAll(lockWaitDetails());
      commit.countDown();
    } finally {
      startHold.countDown();
      commit.countDown();
    }
    List<Throwable> failures = failuresOf(futures);
    log.info("6a holdBlockedOn={} outcomes={}", holdBlockedOn, outcomes);

    assertThat(failures).as("예외(교착 등)").isEmpty();
    assertThat(tablesOf(holdBlockedOn)).as("hold가 기다린 잠금").containsExactly("users");
    assertThat(outcomes).containsExactlyInAnyOrderEntriesOf(Map.of(PROCESSED, 1, "SLOT_FULL", 1));
    assertReHoldCaseOffered(c);
  }

  @Test
  @DisplayName("취소한 사람의 같은 슬롯 재hold가 끝나기 전이면 배정은 users에서 기다렸다가 1순위를 OFFERED로 고르고 hold는 SLOT_FULL이다")
  void cancellerReHoldFirstThenAssignmentOffers() throws Exception {
    ReHoldCase c = insertReHoldCase();
    Map<String, Integer> outcomes = new ConcurrentHashMap<>();
    CountDownLatch uncommitted = new CountDownLatch(1);
    CountDownLatch commit = new CountDownLatch(1);
    CountDownLatch startAssignment = new CountDownLatch(1);
    List<Future<?>> futures = new ArrayList<>();
    List<Map<String, Object>> assignmentBlockedOn = new ArrayList<>();
    // SLOT_FULL로 롤백 전용이 된 트랜잭션을 놓지 않고 쥐고 있다가 롤백한다
    futures.add(
        submitUncommitted(
            uncommitted, commit, () -> holdRecording(c.cancellerId(), c.slotId(), outcomes)));
    futures.add(executor.submit(afterLatch(startAssignment, () -> process(c, outcomes))));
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
    log.info("6b assignmentBlockedOn={} outcomes={}", assignmentBlockedOn, outcomes);

    assertThat(failures).as("예외(교착 등)").isEmpty();
    assertThat(tablesOf(assignmentBlockedOn)).as("배정이 기다린 잠금").containsExactly("users");
    assertThat(outcomes).containsExactlyInAnyOrderEntriesOf(Map.of(PROCESSED, 1, "SLOT_FULL", 1));
    assertReHoldCaseOffered(c);
  }

  @Test
  @DisplayName("취소한 사람의 같은 슬롯 재hold와 배정이 동시에 오면 교착 없이 hold는 늘 SLOT_FULL이고 1순위가 OFFERED다")
  void cancellerReHoldAndAssignmentRace() throws Exception {
    for (int round = 0; round < RACE_ROUNDS; round++) {
      ReHoldCase c = insertReHoldCase();
      Map<String, Integer> outcomes = new ConcurrentHashMap<>();
      List<Throwable> failures =
          race(
              () -> holdRecording(c.cancellerId(), c.slotId(), outcomes),
              () -> process(c, outcomes));

      assertThat(failures).as("round %d 예외(교착 등)", round).isEmpty();
      assertThat(outcomes)
          .as("round %d", round)
          .containsExactlyInAnyOrderEntriesOf(Map.of(PROCESSED, 1, "SLOT_FULL", 1));
      assertReHoldCaseOffered(c);
    }
  }

  // --- 7. 같은 슬롯 새 대기 등록 ---

  @Test
  @DisplayName("같은 슬롯 새 대기 등록이 커밋 전이면 배정은 slot에서 기다렸다가 교착 없이 1순위를 OFFERED로 고르고 새 등록은 WAITING이다")
  void registerFirstThenAssignmentOffersFirst() throws Exception {
    Long slotId = insertSlot(nextDay++, 10, 1, 0);
    Long cancellerId = insertUser();
    Long cancelledId = insertConfirmedWithPayment(cancellerId, slotId);
    Long first = insertWaitlist(insertUser(), slotId, 10);
    Long newcomerId = insertUser();
    UUID eventId = cancel(cancellerId, cancelledId);

    Map<String, Integer> outcomes = new ConcurrentHashMap<>();
    List<Map<String, Object>> assignmentBlockedOn = new ArrayList<>();
    List<Throwable> failures =
        registerUncommittedThenProcess(
            newcomerId, slotId, eventId, cancelledId, outcomes, assignmentBlockedOn);
    log.info("7a assignmentBlockedOn={} outcomes={}", assignmentBlockedOn, outcomes);

    assertThat(failures).as("예외(교착 등)").isEmpty();
    assertThat(tablesOf(assignmentBlockedOn)).as("배정이 기다린 잠금").containsExactly("slot");
    assertThat(outcomes).containsExactlyInAnyOrderEntriesOf(Map.of(REGISTERED, 1, PROCESSED, 1));
    Long newcomer = waitlistIdOf(newcomerId, slotId);
    assertThat(waitlistStatuses(first, newcomer)).containsExactly("OFFERED", "WAITING");
    assertThat(successionHeldWaitlistIds(slotId)).containsExactly(first);
    assertThat(slotCounters(slotId)).containsExactly(0, 0);
  }

  @Test
  @DisplayName("앞 순번이 모두 건너뛰어져 잠그지 못한 새 등록자 차례가 되면 재시도 예외로 전부 롤백하고 다시 처리하면 새 등록자가 OFFERED다")
  void registerFirstThenNewcomerTurnNeedsRetry() throws Exception {
    int day = nextDay++;
    Long slotId = insertSlot(day, 10, 1, 0);
    Long cancellerId = insertUser();
    Long cancelledId = insertConfirmedWithPayment(cancellerId, slotId);
    Long firstUserId = insertUser();
    // 1순위는 같은 날 다른 슬롯 확정 예약이 있어 SKIPPED_LIMIT가 된다
    Long sameDaySlotId = insertSlot(day, 14, 1, 0);
    insertReservation(firstUserId, sameDaySlotId, "CONFIRMED");
    Long first = insertWaitlist(firstUserId, slotId, 10);
    Long newcomerId = insertUser();
    UUID eventId = cancel(cancellerId, cancelledId);

    Map<String, Integer> outcomes = new ConcurrentHashMap<>();
    List<Map<String, Object>> assignmentBlockedOn = new ArrayList<>();
    List<Throwable> failures =
        registerUncommittedThenProcess(
            newcomerId, slotId, eventId, cancelledId, outcomes, assignmentBlockedOn);
    log.info("7b assignmentBlockedOn={} outcomes={}", assignmentBlockedOn, outcomes);

    assertThat(failures).as("예외(교착 등)").isEmpty();
    assertThat(tablesOf(assignmentBlockedOn)).as("배정이 기다린 잠금").containsExactly("slot");
    assertThat(outcomes).containsExactlyInAnyOrderEntriesOf(Map.of(REGISTERED, 1, RETRY_NEEDED, 1));
    Long newcomer = waitlistIdOf(newcomerId, slotId);
    // 건너뛰기까지 모두 롤백됐다
    assertThat(inboxCount(eventId)).isZero();
    assertThat(waitlistStatuses(first, newcomer)).containsExactly("WAITING", "WAITING");
    assertThat(slotCounters(slotId)).containsExactly(0, 1);
    assertThat(eventHistoryCount(eventId)).isZero();
    assertThat(notifications()).isEmpty();

    // Kafka 재시도에 해당하는 다음 시도
    process(eventId, slotId, cancelledId);

    assertThat(inboxCount(eventId)).isEqualTo(1);
    assertThat(waitlistStatuses(first, newcomer)).containsExactly("SKIPPED_LIMIT", "OFFERED");
    assertThat(successionHeldWaitlistIds(slotId)).containsExactly(newcomer);
    assertThat(slotCounters(slotId)).containsExactly(0, 0);
    assertThat(notifications())
        .containsExactlyInAnyOrder(
            List.of(newcomerId, "OFFERED"), List.of(cancellerId, "HANDED_OVER"));
  }

  /**
   * 순서를 고정하지 않는다. 배정이 등록보다 먼저 끝나면 1순위를 건너뛴 뒤 대기자가 없어 자리를 일반 예약으로 열고(#72), 뒤이은 등록은
   * slot 잠금 읽기로 남은 자리를 보고 SLOT_AVAILABLE로 거절된다(개방 경로). 등록이 배정의 스냅샷 전에 커밋되면 새 등록자를 미리 잠가 바로
   * OFFERED, 그 사이에 커밋되면 재시도 예외 뒤 다음 시도에서 OFFERED다(OFFERED 경로).
   */
  @Test
  @DisplayName("같은 슬롯 새 대기 등록과 배정이 동시에 오면 교착 없이, 재시도가 필요해도 다음 시도에서 끝나고 정합성을 지킨다")
  void registerAndAssignmentRace() throws Exception {
    Map<String, Integer> paths = new ConcurrentHashMap<>();
    for (int round = 0; round < RACE_ROUNDS; round++) {
      int day = nextDay++;
      Long slotId = insertSlot(day, 10, 1, 0);
      Long cancellerId = insertUser();
      Long cancelledId = insertConfirmedWithPayment(cancellerId, slotId);
      Long firstUserId = insertUser();
      insertReservation(firstUserId, insertSlot(day, 14, 1, 0), "CONFIRMED");
      Long first = insertWaitlist(firstUserId, slotId, 10);
      Long newcomerId = insertUser();
      UUID eventId = cancel(cancellerId, cancelledId);
      Map<String, Integer> outcomes = new ConcurrentHashMap<>();

      List<Throwable> failures =
          race(
              () -> registerRecording(newcomerId, slotId, outcomes),
              () -> processRecording(eventId, slotId, cancelledId, outcomes));
      assertThat(failures).as("round %d 예외(교착 등)", round).isEmpty();
      boolean registered = outcomes.containsKey(REGISTERED);
      if (!registered) {
        // 개방 경로: 배정이 먼저 끝나 자리를 열었고, 등록은 남은 자리를 보고 거절됐다
        assertThat(outcomes)
            .as("round %d 개방 경로 %s", round, outcomes)
            .containsExactlyInAnyOrderEntriesOf(Map.of(SLOT_AVAILABLE, 1, PROCESSED, 1));
        assertThat(inboxCount(eventId)).isEqualTo(1);
        assertThat(waitlistStatuses(first)).containsExactly("SKIPPED_LIMIT");
        assertThat(
                count(
                    "SELECT COUNT(*) FROM waitlist WHERE user_id = ? AND slot_id = ?",
                    newcomerId,
                    slotId))
            .as("round %d 새 등록자 대기 행", round)
            .isZero();
        assertThat(successionHeldWaitlistIds(slotId)).isEmpty();
        assertThat(slotCounters(slotId)).as("round %d", round).containsExactly(1, 0);
        paths.merge("opened-before-register", 1, Integer::sum);
        continue;
      }
      assertThat(outcomes.get(REGISTERED)).as("round %d 등록 %s", round, outcomes).isEqualTo(1);
      boolean retried = outcomes.containsKey(RETRY_NEEDED);
      if (retried) {
        // Kafka 재시도에 해당하는 다음 시도
        processRecording(eventId, slotId, cancelledId, outcomes);
      }
      assertThat(outcomes.get(PROCESSED)).as("round %d 처리 %s", round, outcomes).isEqualTo(1);
      assertThat(inboxCount(eventId)).isEqualTo(1);

      Long newcomer = waitlistIdOf(newcomerId, slotId);
      List<String> statuses = waitlistStatuses(first, newcomer);
      assertThat(statuses.get(0)).as("round %d 1순위", round).isEqualTo("SKIPPED_LIMIT");
      // OFFERED 경로: 등록이 성공했으면 자리가 열리기 전에 들어온 것이라 새 등록자가 배정받는다
      assertThat(statuses.get(1)).as("round %d 새 등록자", round).isEqualTo("OFFERED");
      assertThat(successionHeldWaitlistIds(slotId)).containsExactly(newcomer);
      assertThat(slotCounters(slotId)).as("round %d", round).containsExactly(0, 0);
      paths.merge(retried ? "offered-after-retry" : "offered", 1, Integer::sum);
    }
    log.info("7c register/assignment race rounds={} paths={}", RACE_ROUNDS, paths);
  }

  // --- 8. 한 사용자가 대기한 두 슬롯 동시 취소 ---

  @Test
  @DisplayName(
      "한 사용자가 1순위로 대기한 같은 날 두 슬롯의 취소 이벤트를 동시에 처리하면 교착 없이 한쪽만 OFFERED, 다른 쪽은 SKIPPED_LIMIT이다")
  void oneUserFirstOnTwoSameDaySlots() throws Exception {
    int day = nextDay++;
    Long slotA = insertSlot(day, 10, 1, 0);
    Long slotB = insertSlot(day, 14, 1, 0);
    Long cancellerA = insertUser();
    Long cancellerB = insertUser();
    Long reservationA = insertConfirmedWithPayment(cancellerA, slotA);
    Long reservationB = insertConfirmedWithPayment(cancellerB, slotB);
    Long sharedUserId = insertUser();
    Long sharedOnA = insertWaitlist(sharedUserId, slotA, 30);
    Long sharedOnB = insertWaitlist(sharedUserId, slotB, 30);
    Long secondOnA = insertWaitlist(insertUser(), slotA, 20);
    Long secondOnB = insertWaitlist(insertUser(), slotB, 20);
    UUID eventA = cancel(cancellerA, reservationA);
    UUID eventB = cancel(cancellerB, reservationB);

    Map<String, Integer> outcomes = new ConcurrentHashMap<>();
    CountDownLatch ready = new CountDownLatch(2);
    CountDownLatch start = new CountDownLatch(1);
    List<Future<?>> futures = new ArrayList<>();
    List<Map<String, Object>> blockedOn = new ArrayList<>();
    try {
      futures.add(
          executor.submit(
              startTogether(
                  ready, start, () -> processRecording(eventA, slotA, reservationA, outcomes))));
      futures.add(
          executor.submit(
              startTogether(
                  ready, start, () -> processRecording(eventB, slotB, reservationB, outcomes))));
      assertThat(ready.await(TIMEOUT_SECONDS, TimeUnit.SECONDS)).isTrue();
      // 공통 대기자의 users 행을 먼저 잡아 두 처리가 모두 기다리게 한 뒤 놓는다
      transactionTemplate.executeWithoutResult(
          status -> {
            lockUser(sharedUserId);
            start.countDown();
            awaitLockWaits(2);
            blockedOn.addAll(lockWaitDetails());
          });
    } finally {
      start.countDown();
    }
    List<Throwable> failures = failuresOf(futures);
    log.info("8 blockedOn={} outcomes={}", blockedOn, outcomes);

    assertThat(failures).as("처리 쪽 예외(교착 등)").isEmpty();
    assertThat(tablesOf(blockedOn)).as("두 처리가 기다린 잠금").containsExactly("users", "users");
    assertThat(outcomes).containsExactlyInAnyOrderEntriesOf(Map.of(PROCESSED, 2));
    List<String> shared = waitlistStatuses(sharedOnA, sharedOnB);
    assertThat(shared).containsExactlyInAnyOrder("OFFERED", "SKIPPED_LIMIT");
    boolean aWon = shared.get(0).equals("OFFERED");
    assertThat(waitlistStatuses(secondOnA, secondOnB))
        .containsExactly(aWon ? "WAITING" : "OFFERED", aWon ? "OFFERED" : "WAITING");
    assertThat(successionHeldWaitlistIds(slotA)).containsExactly(aWon ? sharedOnA : secondOnA);
    assertThat(successionHeldWaitlistIds(slotB)).containsExactly(aWon ? secondOnB : sharedOnB);
    assertThat(slotCounters(slotA)).containsExactly(0, 0);
    assertThat(slotCounters(slotB)).containsExactly(0, 0);
    assertThat(
            count(
                "SELECT COUNT(*) FROM reservation WHERE user_id = ? AND status = 'HELD'",
                sharedUserId))
        .isEqualTo(1);
  }

  // --- 9. 1순위의 다른 슬롯 NORMAL HELD 동시 만료 ---

  @Test
  @DisplayName("1순위의 같은 날 NORMAL HELD 만료가 커밋 전이면 배정은 users에서 기다렸다가 만료를 보고 1순위를 OFFERED로 고른다")
  void expiryFirstThenAssignmentOffersFirst() throws Exception {
    ExpiryCase c = insertExpiryCase();
    Map<String, Integer> outcomes = new ConcurrentHashMap<>();
    CountDownLatch uncommitted = new CountDownLatch(1);
    CountDownLatch commit = new CountDownLatch(1);
    CountDownLatch startAssignment = new CountDownLatch(1);
    List<Future<?>> futures = new ArrayList<>();
    List<Map<String, Object>> assignmentBlockedOn = new ArrayList<>();
    futures.add(submitUncommitted(uncommitted, commit, () -> expireRecording(c, outcomes)));
    futures.add(executor.submit(afterLatch(startAssignment, () -> process(c, outcomes))));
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
    log.info("9a assignmentBlockedOn={} outcomes={}", assignmentBlockedOn, outcomes);

    assertThat(failures).as("예외(교착 등)").isEmpty();
    assertThat(tablesOf(assignmentBlockedOn)).as("배정이 기다린 잠금").containsExactly("users");
    assertThat(outcomes).containsExactlyInAnyOrderEntriesOf(Map.of(EXPIRED, 1, PROCESSED, 1));
    // 배정의 스냅샷은 만료 커밋 전에 고정됐지만, FOR SHARE 잠금 읽기라 만료를 본다
    assertExpiredThenFirstOffered(c);
  }

  @Test
  @DisplayName(
      "배정이 커밋 전이면 1순위의 같은 날 NORMAL HELD 만료는 users에서 기다리고, 배정은 1순위를 SKIPPED_LIMIT로 넘겨 2순위가 OFFERED다")
  void assignmentFirstThenExpiryWaits() throws Exception {
    ExpiryCase c = insertExpiryCase();
    Map<String, Integer> outcomes = new ConcurrentHashMap<>();
    CountDownLatch uncommitted = new CountDownLatch(1);
    CountDownLatch commit = new CountDownLatch(1);
    CountDownLatch startExpiry = new CountDownLatch(1);
    List<Future<?>> futures = new ArrayList<>();
    List<Map<String, Object>> expiryBlockedOn = new ArrayList<>();
    futures.add(submitUncommitted(uncommitted, commit, () -> process(c, outcomes)));
    futures.add(executor.submit(afterLatch(startExpiry, () -> expireRecording(c, outcomes))));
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
    log.info("9b expiryBlockedOn={} outcomes={}", expiryBlockedOn, outcomes);

    assertThat(failures).as("예외(교착 등)").isEmpty();
    assertThat(tablesOf(expiryBlockedOn)).as("만료가 기다린 잠금").containsExactly("users");
    assertThat(outcomes).containsExactlyInAnyOrderEntriesOf(Map.of(EXPIRED, 1, PROCESSED, 1));
    assertExpiredThenFirstSkipped(c);
  }

  @Test
  @DisplayName("1순위의 같은 날 NORMAL HELD 만료와 배정이 동시에 오면 교착 없이 어느 쪽이 이겨도 1인 한도를 지킨다")
  void expiryAndAssignmentRace() throws Exception {
    Map<String, Integer> winners = new ConcurrentHashMap<>();
    for (int round = 0; round < RACE_ROUNDS; round++) {
      ExpiryCase c = insertExpiryCase();
      Map<String, Integer> outcomes = new ConcurrentHashMap<>();
      List<Throwable> failures =
          race(() -> expireRecording(c, outcomes), () -> process(c, outcomes));

      assertThat(failures).as("round %d 예외(교착 등)", round).isEmpty();
      assertThat(outcomes)
          .as("round %d", round)
          .containsExactlyInAnyOrderEntriesOf(Map.of(EXPIRED, 1, PROCESSED, 1));
      if (waitlistStatuses(c.first()).get(0).equals("OFFERED")) {
        assertExpiredThenFirstOffered(c);
        winners.merge("expiry", 1, Integer::sum);
      } else {
        assertExpiredThenFirstSkipped(c);
        winners.merge("assignment", 1, Integer::sum);
      }
    }
    log.info("9c expiry/assignment race rounds={} winners={}", RACE_ROUNDS, winners);
  }

  // --- 경우별 준비와 확인 ---

  /** 승계 대상 슬롯(대기 1·2순위)과, 1순위가 hold할 같은 날 다른 빈 슬롯. */
  private record SameDayHoldCase(
      Long slotId,
      Long otherSlotId,
      Long cancellerId,
      Long cancelledId,
      UUID eventId,
      Long firstUserId,
      Long first,
      Long second) {}

  private SameDayHoldCase insertSameDayHoldCase() {
    int day = nextDay++;
    Long slotId = insertSlot(day, 10, 1, 0);
    Long otherSlotId = insertSlot(day, 14, 1, 1);
    Long cancellerId = insertUser();
    Long cancelledId = insertConfirmedWithPayment(cancellerId, slotId);
    Long firstUserId = insertUser();
    Long first = insertWaitlist(firstUserId, slotId, 20);
    Long second = insertWaitlist(insertUser(), slotId, 10);
    UUID eventId = cancel(cancellerId, cancelledId);
    return new SameDayHoldCase(
        slotId, otherSlotId, cancellerId, cancelledId, eventId, firstUserId, first, second);
  }

  private void process(SameDayHoldCase c, Map<String, Integer> outcomes) {
    processRecording(c.eventId(), c.slotId(), c.cancelledId(), outcomes);
  }

  private void assertSkippedFirstAndOfferedSecond(SameDayHoldCase c) {
    assertThat(waitlistStatuses(c.first(), c.second())).containsExactly("SKIPPED_LIMIT", "OFFERED");
    assertThat(successionHeldWaitlistIds(c.slotId())).containsExactly(c.second());
    assertThat(slotCounters(c.slotId())).containsExactly(0, 0);
    assertThat(slotCounters(c.otherSlotId())).containsExactly(0, 0);
    assertThat(activeReservationStatuses(c.firstUserId())).containsExactly("NORMAL:HELD");
  }

  private void assertOfferedFirst(SameDayHoldCase c) {
    assertThat(waitlistStatuses(c.first(), c.second())).containsExactly("OFFERED", "WAITING");
    assertThat(successionHeldWaitlistIds(c.slotId())).containsExactly(c.first());
    assertThat(slotCounters(c.slotId())).containsExactly(0, 0);
    assertThat(activeReservationStatuses(c.firstUserId())).containsExactly("SUCCESSION:HELD");
  }

  /** 정원 1 슬롯을 확정 취소한 사람과 대기 1순위. */
  private record ReHoldCase(
      Long slotId, Long cancellerId, Long cancelledId, UUID eventId, Long first) {}

  private ReHoldCase insertReHoldCase() {
    Long slotId = insertSlot(nextDay++, 10, 1, 0);
    Long cancellerId = insertUser();
    Long cancelledId = insertConfirmedWithPayment(cancellerId, slotId);
    Long first = insertWaitlist(insertUser(), slotId, 10);
    UUID eventId = cancel(cancellerId, cancelledId);
    return new ReHoldCase(slotId, cancellerId, cancelledId, eventId, first);
  }

  private void process(ReHoldCase c, Map<String, Integer> outcomes) {
    processRecording(c.eventId(), c.slotId(), c.cancelledId(), outcomes);
  }

  private void assertReHoldCaseOffered(ReHoldCase c) {
    assertThat(waitlistStatuses(c.first())).containsExactly("OFFERED");
    assertThat(successionHeldWaitlistIds(c.slotId())).containsExactly(c.first());
    assertThat(slotCounters(c.slotId())).containsExactly(0, 0);
    assertThat(activeReservationStatuses(c.cancellerId())).isEmpty();
  }

  /** 승계 대상 슬롯과, 1순위가 같은 날 다른 슬롯에 가진 기한 지난 NORMAL HELD. */
  private record ExpiryCase(
      Long slotId,
      Long otherSlotId,
      Long cancelledId,
      UUID eventId,
      Long firstUserId,
      Long heldId,
      Long first,
      Long second) {}

  private ExpiryCase insertExpiryCase() {
    int day = nextDay++;
    Long slotId = insertSlot(day, 10, 1, 0);
    Long otherSlotId = insertSlot(day, 14, 1, 0);
    Long cancellerId = insertUser();
    Long cancelledId = insertConfirmedWithPayment(cancellerId, slotId);
    Long firstUserId = insertUser();
    jdbcTemplate.update(
        "INSERT INTO reservation (reservation_no, user_id, slot_id, type, expires_at, status) "
            + "VALUES (?, ?, ?, 'NORMAL', NOW(6) - INTERVAL 1 SECOND, 'HELD')",
        nextReservationNo(),
        firstUserId,
        otherSlotId);
    Long heldId = lastId("reservation");
    Long first = insertWaitlist(firstUserId, slotId, 20);
    Long second = insertWaitlist(insertUser(), slotId, 10);
    UUID eventId = cancel(cancellerId, cancelledId);
    return new ExpiryCase(
        slotId, otherSlotId, cancelledId, eventId, firstUserId, heldId, first, second);
  }

  private void process(ExpiryCase c, Map<String, Integer> outcomes) {
    processRecording(c.eventId(), c.slotId(), c.cancelledId(), outcomes);
  }

  private void expireRecording(ExpiryCase c, Map<String, Integer> outcomes) {
    recordOutcome(outcomes, EXPIRED, () -> reservationExpiryService.expire(c.heldId()));
  }

  private void assertExpiredThenFirstOffered(ExpiryCase c) {
    assertThat(reservationStatus(c.heldId())).isEqualTo("EXPIRED");
    assertThat(slotCounters(c.otherSlotId())).containsExactly(1, 0);
    assertThat(waitlistStatuses(c.first(), c.second())).containsExactly("OFFERED", "WAITING");
    assertThat(successionHeldWaitlistIds(c.slotId())).containsExactly(c.first());
    assertThat(slotCounters(c.slotId())).containsExactly(0, 0);
  }

  private void assertExpiredThenFirstSkipped(ExpiryCase c) {
    assertThat(reservationStatus(c.heldId())).isEqualTo("EXPIRED");
    assertThat(slotCounters(c.otherSlotId())).containsExactly(1, 0);
    assertThat(waitlistStatuses(c.first(), c.second())).containsExactly("SKIPPED_LIMIT", "OFFERED");
    assertThat(successionHeldWaitlistIds(c.slotId())).containsExactly(c.second());
    assertThat(slotCounters(c.slotId())).containsExactly(0, 0);
  }

  /** 새 대기 등록을 커밋 전으로 세워 두고 배정을 출발시킨다. 배정이 잠금을 기다리는 것을 본 뒤 등록을 커밋한다. */
  private List<Throwable> registerUncommittedThenProcess(
      Long newcomerId,
      Long slotId,
      UUID eventId,
      Long cancelledId,
      Map<String, Integer> outcomes,
      List<Map<String, Object>> assignmentBlockedOn)
      throws Exception {
    CountDownLatch uncommitted = new CountDownLatch(1);
    CountDownLatch commit = new CountDownLatch(1);
    CountDownLatch startAssignment = new CountDownLatch(1);
    List<Future<?>> futures = new ArrayList<>();
    futures.add(
        submitUncommitted(
            uncommitted, commit, () -> registerRecording(newcomerId, slotId, outcomes)));
    futures.add(
        executor.submit(
            afterLatch(
                startAssignment, () -> processRecording(eventId, slotId, cancelledId, outcomes))));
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
    return failuresOf(futures);
  }

  // --- 실행 ---

  private void process(UUID eventId, Long slotId, Long cancelledReservationId) {
    inboxService.process(
        new ReceivedEvent(
            eventId, slotId, new ReservationCancelledPayload(cancelledReservationId)));
  }

  /** 배정을 처리하고 결과를 센다. 잠그지 못한 사람이 1순위면 RETRY_NEEDED다. 그 밖의 예외는 그대로 던진다. */
  private void processRecording(
      UUID eventId, Long slotId, Long cancelledReservationId, Map<String, Integer> outcomes) {
    try {
      process(eventId, slotId, cancelledReservationId);
      outcomes.merge(PROCESSED, 1, Integer::sum);
    } catch (RuntimeException e) {
      if (e.getMessage() == null || !e.getMessage().contains(NOT_LOCKED_MESSAGE)) {
        throw e;
      }
      outcomes.merge(RETRY_NEEDED, 1, Integer::sum);
    }
  }

  private void holdRecording(Long userId, Long slotId, Map<String, Integer> outcomes) {
    recordOutcome(outcomes, HELD, () -> reservationService.hold(userId, slotId));
  }

  private void cancelWaitlistRecording(
      Long userId, Long waitlistId, Map<String, Integer> outcomes) {
    recordOutcome(outcomes, CANCELLED, () -> waitlistService.cancel(userId, waitlistId));
  }

  private void registerRecording(Long userId, Long slotId, Map<String, Integer> outcomes) {
    recordOutcome(outcomes, REGISTERED, () -> waitlistService.register(userId, slotId));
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
   * work를 바깥 트랜잭션 안에서 실행하고, 끝나면 uncommitted를 열고 commit이 열릴 때까지 커밋하지 않는다. 서비스의 @Transactional은
   * REQUIRED라 바깥 트랜잭션에 합류한다. 업무 오류로 롤백 전용이 됐으면 예외 없이 롤백한다.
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
                if (status.isRollbackOnly()) {
                  status.setRollbackOnly();
                }
              });
          return null;
        });
  }

  /** 두 작업을 준비시킨 뒤 한 번에 출발시키고, 업무 오류가 아닌 예외를 모아 돌려준다. */
  private List<Throwable> race(Runnable left, Runnable right) throws Exception {
    CountDownLatch ready = new CountDownLatch(2);
    CountDownLatch start = new CountDownLatch(1);
    List<Future<?>> futures = new ArrayList<>();
    try {
      futures.add(executor.submit(startTogether(ready, start, left)));
      futures.add(executor.submit(startTogether(ready, start, right)));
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

  /** information_schema.innodb_trx는 0.1초쯤 캐시되어 앞 테스트의 대기가 보일 수 있으므로 쓰지 않는다. */
  private int countLockWaits() {
    return rootJdbcTemplate.queryForObject(
        "SELECT COUNT(DISTINCT requesting_engine_transaction_id) FROM performance_schema.data_lock_waits",
        Integer.class);
  }

  /**
   * 기다리는 잠금 요청마다 테이블·인덱스·잠금 종류 1행. data_lock_waits는 (기다리는 요청, 막는 잠금) 쌍마다 1행이라 같은 행을 앞서 기다리는
   * 요청이 있으면 한 요청이 여러 번 나오므로 요청 기준으로 센다.
   */
  private List<Map<String, Object>> lockWaitDetails() {
    return rootJdbcTemplate.queryForList(
        "SELECT l.OBJECT_NAME, l.INDEX_NAME, l.LOCK_TYPE, l.LOCK_MODE, l.LOCK_DATA "
            + "FROM performance_schema.data_locks l "
            + "WHERE l.ENGINE_LOCK_ID IN "
            + "(SELECT REQUESTING_ENGINE_LOCK_ID FROM performance_schema.data_lock_waits)");
  }

  /** 잠금을 기다리는 트랜잭션이 이미 쥐고 있는 X 행 잠금. */
  private List<Map<String, Object>> heldExclusiveLocks() {
    return rootJdbcTemplate.queryForList(
        "SELECT l.OBJECT_NAME, l.INDEX_NAME, l.LOCK_MODE, l.LOCK_DATA "
            + "FROM performance_schema.data_locks l "
            + "WHERE l.LOCK_TYPE = 'RECORD' AND l.LOCK_STATUS = 'GRANTED' AND l.LOCK_MODE LIKE 'X%' "
            + "AND l.ENGINE_TRANSACTION_ID IN "
            + "(SELECT REQUESTING_ENGINE_TRANSACTION_ID FROM performance_schema.data_lock_waits)");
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

  /** 그 사용자의 진행 중 예약 "type:status". */
  private List<String> activeReservationStatuses(Long userId) {
    return jdbcTemplate.queryForList(
        "SELECT CONCAT(type, ':', status) FROM reservation "
            + "WHERE user_id = ? AND status IN ('HELD', 'CONFIRMED') ORDER BY id",
        String.class,
        userId);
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

  /** 배정이 남긴 이력 수. 같은 eventId인 취소 자신의 이력은 뺀다. */
  private int eventHistoryCount(UUID eventId) {
    return count(
        "SELECT COUNT(*) FROM status_history WHERE event_id = ? AND to_status <> 'CANCELLED'",
        eventId.toString());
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
            "SELECT event_id FROM outbox ORDER BY id DESC LIMIT 1", String.class));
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
    String key = "succ-cc-" + UUID.randomUUID().toString().substring(0, 8);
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
    String email = "succession-cc-" + UUID.randomUUID() + "@example.com";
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
        "succession-cc-" + UUID.randomUUID());
    return reservationId;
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
    return "FP-SCC-%06d".formatted(++sequence);
  }

  private Long lastId(String table) {
    return jdbcTemplate.queryForObject("SELECT MAX(id) FROM " + table, Long.class);
  }
}
