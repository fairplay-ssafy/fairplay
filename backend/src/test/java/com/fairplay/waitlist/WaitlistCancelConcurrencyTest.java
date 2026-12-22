package com.fairplay.waitlist;

import static org.assertj.core.api.Assertions.assertThat;

import com.fairplay.TestcontainersConfiguration;
import com.fairplay.global.error.BusinessException;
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
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.MySQLContainer;

/**
 * 대기 취소 동시성 테스트 (adr/64-waitlist-cancel-lock-order.md).
 *
 * <p>취소는 users → slot → 대기 행 순서로 잠근다. 배정은 아직 없으므로(#70) #70이 따라야 할 같은 순서를 흉내 낸 배정과 겨룬다. 순서는
 * sleep이 아니라 잠금 대기(performance_schema)와 latch로 고정한다. 컨텍스트(MySQL·Kafka 컨테이너)를 함께 쓰도록 설정을
 * WaitlistRegisterConcurrencyTest와 똑같이 둔다.
 */
@SpringBootTest(properties = "spring.datasource.hikari.maximum-pool-size=30")
@Import(TestcontainersConfiguration.class)
class WaitlistCancelConcurrencyTest {

  private static final Logger log = LoggerFactory.getLogger(WaitlistCancelConcurrencyTest.class);
  private static final long TIMEOUT_SECONDS = 30;
  private static final long POLL_MILLIS = 100;
  private static final String CANCELLED = "CANCELLED";
  private static final String REGISTERED = "REGISTERED";
  private static final String INVALID_STATE = "INVALID_STATE";
  private static final int RACE_ROUNDS = 30;

  @Autowired WaitlistService waitlistService;
  @Autowired TransactionTemplate transactionTemplate;
  @Autowired JdbcTemplate jdbcTemplate;
  @Autowired MySQLContainer<?> mysqlContainer;

  private JdbcTemplate rootJdbcTemplate;
  private Long spaceId;
  private int nextDay;
  private ExecutorService executor;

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
  }

  /** 정합성 검사 뒤에, 컨텍스트를 함께 쓰는 다른 테스트가 slot·users를 지울 수 있게 행을 남기지 않는다. */
  @AfterEach
  void tearDown() throws InterruptedException {
    executor.shutdownNow();
    assertThat(executor.awaitTermination(TIMEOUT_SECONDS, TimeUnit.SECONDS)).isTrue();
    try {
      assertConsistencyQueriesReturnNoRows();
    } finally {
      deleteAll();
    }
  }

  @Test
  @DisplayName("같은 대기를 동시에 2번 취소하면 1건만 성공하고 1건은 INVALID_STATE이며 이력은 1행이다")
  void doubleCancelSucceedsOnce() throws Exception {
    Long userId = insertUser();
    Long waitlistId = insertWaitlist(userId, insertFullSlot());
    Map<String, Integer> counts = new ConcurrentHashMap<>();
    CountDownLatch ready = new CountDownLatch(2);
    CountDownLatch start = new CountDownLatch(1);
    List<Future<?>> futures = new ArrayList<>();
    try {
      for (int i = 0; i < 2; i++) {
        futures.add(
            executor.submit(startTogether(ready, start, () -> cancel(userId, waitlistId, counts))));
      }
      assertThat(ready.await(TIMEOUT_SECONDS, TimeUnit.SECONDS)).isTrue();

      // 대기 행을 먼저 잠가 두 취소가 모두 잠금을 기다리게 한 뒤 놓는다.
      transactionTemplate.executeWithoutResult(
          status -> {
            jdbcTemplate.queryForObject(
                "SELECT id FROM waitlist WHERE id = ? FOR UPDATE", Long.class, waitlistId);
            start.countDown();
            awaitLockWaits(2);
          });
      for (Future<?> future : futures) {
        future.get(TIMEOUT_SECONDS, TimeUnit.SECONDS);
      }
    } finally {
      start.countDown();
    }

    assertThat(counts).containsExactlyInAnyOrderEntriesOf(Map.of(CANCELLED, 1, INVALID_STATE, 1));
    assertThat(waitlistStatus(waitlistId)).isEqualTo(CANCELLED);
    assertThat(histories(waitlistId)).containsExactly("WAITING->CANCELLED");
  }

  /** 2a. 배정이 끝까지 실행된 뒤 커밋 전이다. 취소는 첫 쿼리인 users 잠금에서 기다린다. */
  @Test
  @DisplayName("배정이 1순위를 OFFERED로 바꾸고 커밋 전이면 취소는 users에서 기다렸다가 INVALID_STATE이고 대기는 OFFERED로 남는다")
  void cancelWaitsOnUsersForAssignmentAndIsRejected() throws Exception {
    Long slotId = insertSlotWithPendingSeat();
    Long firstUserId = insertUser();
    Long first = insertWaitlist(firstUserId, slotId);
    Long second = insertWaitlist(insertUser(), slotId);
    Map<String, Integer> counts = new ConcurrentHashMap<>();
    CountDownLatch start = new CountDownLatch(1);
    Future<?> cancelling =
        executor.submit(
            () -> {
              awaitLatch(start);
              cancel(firstUserId, first, counts);
              return null;
            });

    List<Map<String, Object>> cancelBlockedOn = new ArrayList<>();
    Assignment assignment;
    try {
      assignment =
          transactionTemplate.execute(
              status -> {
                Assignment result = assign(slotId);
                start.countDown();
                awaitLockWaits(1);
                cancelBlockedOn.addAll(lockWaitDetails());
                return result;
              });
      cancelling.get(TIMEOUT_SECONDS, TimeUnit.SECONDS);
    } finally {
      start.countDown();
    }
    log.info("2a cancelBlockedOn={}", cancelBlockedOn);

    assertThat(tablesOf(cancelBlockedOn)).as("취소가 기다린 잠금").containsOnly("users");
    assertThat(assignment).isEqualTo(new Assignment(first, first, 1));
    assertThat(counts).containsExactlyInAnyOrderEntriesOf(Map.of(INVALID_STATE, 1));
    assertThat(waitlistStatus(first)).isEqualTo("OFFERED");
    assertThat(waitlistStatus(second)).isEqualTo("WAITING");
    assertThat(successionHeldWaitlistIds(slotId)).containsExactly(first);
    assertThat(slotCounters(slotId)).containsExactly(0, 0);
    assertThat(histories(first)).containsExactly("WAITING->OFFERED");
  }

  /**
   * 2b. 1순위의 취소가 끝까지 실행된 뒤 커밋 전이다. 배정은 1순위를 후보로 읽고 그 users 잠금에서 기다린다. 취소가 커밋되면 다시 고른 1순위가
   * 후보와 달라 아무것도 바꾸지 않고, 다시 시도한 배정이 2순위를 고른다.
   *
   * <p>취소 트랜잭션을 바깥 트랜잭션으로 감싸(REQUIRED로 합류) 커밋을 latch로 미룬다.
   */
  @Test
  @DisplayName("1순위의 취소가 커밋 전이면 배정은 users에서 기다렸다가 후보가 바뀐 것을 알고, 다시 시도하면 2순위를 OFFERED로 고른다")
  void assignmentWaitsOnUsersForCancelAndPicksSecondOnRetry() throws Exception {
    Long slotId = insertSlotWithPendingSeat();
    Long firstUserId = insertUser();
    Long first = insertWaitlist(firstUserId, slotId);
    Long second = insertWaitlist(insertUser(), slotId);
    Long third = insertWaitlist(insertUser(), slotId);
    Map<String, Integer> counts = new ConcurrentHashMap<>();
    CountDownLatch cancelledUncommitted = new CountDownLatch(1);
    CountDownLatch commitCancel = new CountDownLatch(1);
    CountDownLatch startAssignment = new CountDownLatch(1);
    List<Map<String, Object>> assignmentBlockedOn = new ArrayList<>();

    Future<?> cancelling =
        executor.submit(
            () -> {
              transactionTemplate.executeWithoutResult(
                  status -> {
                    cancel(firstUserId, first, counts);
                    cancelledUncommitted.countDown();
                    awaitLatch(commitCancel);
                  });
              return null;
            });
    Future<List<Assignment>> assigning =
        executor.submit(
            () -> {
              awaitLatch(startAssignment);
              return assignWithOneRetry(slotId);
            });
    List<Assignment> attempts;
    try {
      assertThat(cancelledUncommitted.await(TIMEOUT_SECONDS, TimeUnit.SECONDS)).isTrue();
      log.info("2b locks held by uncommitted cancel={}", heldLocks());
      startAssignment.countDown();
      awaitLockWaits(1);
      assignmentBlockedOn.addAll(lockWaitDetails());
      commitCancel.countDown();
      cancelling.get(TIMEOUT_SECONDS, TimeUnit.SECONDS);
      attempts = assigning.get(TIMEOUT_SECONDS, TimeUnit.SECONDS);
    } finally {
      startAssignment.countDown();
      commitCancel.countDown();
    }
    log.info("2b attempts={} assignmentBlockedOn={}", attempts, assignmentBlockedOn);

    assertThat(tablesOf(assignmentBlockedOn)).as("배정이 기다린 잠금").containsOnly("users");
    assertThat(counts).containsExactlyInAnyOrderEntriesOf(Map.of(CANCELLED, 1));
    assertThat(attempts)
        .as("배정 시도별 (후보, 잠금 뒤 1순위, 바뀐 행 수)")
        .containsExactly(new Assignment(first, second, 0), new Assignment(second, second, 1));
    assertThat(waitlistStatus(first)).isEqualTo(CANCELLED);
    assertThat(waitlistStatus(second)).isEqualTo("OFFERED");
    assertThat(waitlistStatus(third)).isEqualTo("WAITING");
    assertThat(successionHeldWaitlistIds(slotId)).containsExactly(second);
    assertThat(slotCounters(slotId)).containsExactly(0, 0);
    assertThat(histories(first)).containsExactly("WAITING->CANCELLED");
    assertThat(histories(second)).containsExactly("WAITING->OFFERED");
  }

  /** 2c-1. 배정이 1순위의 users와 slot을 잡고 대기 행을 고르기 전에 1순위의 취소가 온다. */
  @Test
  @DisplayName("배정이 users·slot을 먼저 잡은 사이 1순위가 취소하면 교착 없이 취소는 users에서 기다렸다가 INVALID_STATE다")
  void assignmentLocksFirstThenCancelWaitsAndIsRejected() throws Exception {
    Long slotId = insertSlotWithPendingSeat();
    Long firstUserId = insertUser();
    Long first = insertWaitlist(firstUserId, slotId);
    Long second = insertWaitlist(insertUser(), slotId);
    Map<String, Integer> counts = new ConcurrentHashMap<>();
    CountDownLatch locked = new CountDownLatch(1);
    Future<?> cancelling =
        executor.submit(
            () -> {
              awaitLatch(locked);
              cancel(firstUserId, first, counts);
              return null;
            });

    List<Map<String, Object>> cancelBlockedOn = new ArrayList<>();
    Throwable assignmentFailure = null;
    Assignment assignment = null;
    try {
      assignment =
          transactionTemplate.execute(
              status -> {
                Candidate candidate = pickCandidate(slotId);
                lockUserThenSlot(candidate, slotId);
                locked.countDown();
                awaitLockWaits(1);
                cancelBlockedOn.addAll(lockWaitDetails());
                return assignLocked(slotId, candidate);
              });
    } catch (RuntimeException e) {
      assignmentFailure = e;
    } finally {
      locked.countDown();
    }
    Throwable cancelFailure = failureOf(cancelling);
    log.info(
        "2c-1 cancelBlockedOn={} assignment={} assignmentFailure={} cancelFailure={} counts={}",
        cancelBlockedOn,
        assignment,
        assignmentFailure,
        cancelFailure,
        counts);

    assertThat(assignmentFailure).as("배정 쪽 예외").isNull();
    assertThat(cancelFailure).as("취소 쪽 예외").isNull();
    assertThat(tablesOf(cancelBlockedOn)).as("취소가 기다린 잠금").containsOnly("users");
    assertThat(assignment).isEqualTo(new Assignment(first, first, 1));
    assertThat(counts).containsExactlyInAnyOrderEntriesOf(Map.of(INVALID_STATE, 1));
    assertThat(waitlistStatus(first)).isEqualTo("OFFERED");
    assertThat(waitlistStatus(second)).isEqualTo("WAITING");
    assertThat(successionHeldWaitlistIds(slotId)).containsExactly(first);
    assertThat(slotCounters(slotId)).containsExactly(0, 0);
  }

  /**
   * 2c-2. 1순위의 취소가 users와 slot을 잡고 대기 행을 바꾸기 전에 배정이 온다.
   *
   * <p>취소를 중간에 세우려고 테스트가 대기 행을 먼저 잠가 둔다. 취소는 users·slot을 잡은 채 조건부 UPDATE에서 기다리고, 그 사이 배정이
   * 출발한다. 취소에서 users 잠금이 빠지면 취소는 slot만 쥐고, 배정은 users를 쥔 채 slot을 기다리며, 취소의 UPDATE가 users에 S 잠금을
   * 잡으려 해 교착이 생긴다.
   */
  @Test
  @DisplayName("취소가 users·slot을 먼저 잡은 사이 배정이 오면 교착 없이 배정은 users에서 기다렸다가, 다시 시도하면 2순위를 고른다")
  void cancelLocksFirstThenAssignmentWaitsAndPicksSecond() throws Exception {
    Long slotId = insertSlotWithPendingSeat();
    Long firstUserId = insertUser();
    Long first = insertWaitlist(firstUserId, slotId);
    Long second = insertWaitlist(insertUser(), slotId);
    Map<String, Integer> counts = new ConcurrentHashMap<>();
    CountDownLatch startCancel = new CountDownLatch(1);
    CountDownLatch startAssignment = new CountDownLatch(1);
    Future<?> cancelling =
        executor.submit(
            () -> {
              awaitLatch(startCancel);
              cancel(firstUserId, first, counts);
              return null;
            });
    Future<List<Assignment>> assigning =
        executor.submit(
            () -> {
              awaitLatch(startAssignment);
              return assignWithOneRetry(slotId);
            });

    List<Map<String, Object>> cancelBlockedOn = new ArrayList<>();
    List<Map<String, Object>> bothBlockedOn = new ArrayList<>();
    try {
      transactionTemplate.executeWithoutResult(
          status -> {
            jdbcTemplate.queryForObject(
                "SELECT id FROM waitlist WHERE id = ? FOR UPDATE", Long.class, first);
            startCancel.countDown();
            awaitLockWaits(1);
            cancelBlockedOn.addAll(lockWaitDetails());
            startAssignment.countDown();
            awaitLockWaits(2);
            bothBlockedOn.addAll(lockWaitDetails());
          });
    } finally {
      startCancel.countDown();
      startAssignment.countDown();
    }
    Throwable cancelFailure = failureOf(cancelling);
    Throwable assignmentFailure = null;
    List<Assignment> attempts = null;
    try {
      attempts = assigning.get(TIMEOUT_SECONDS, TimeUnit.SECONDS);
    } catch (ExecutionException e) {
      assignmentFailure = e.getCause();
    }
    log.info(
        "2c-2 cancelBlockedOn={} bothBlockedOn={} attempts={} assignmentFailure={} cancelFailure={}"
            + " counts={}",
        cancelBlockedOn,
        bothBlockedOn,
        attempts,
        assignmentFailure,
        cancelFailure,
        counts);

    assertThat(tablesOf(cancelBlockedOn)).as("취소가 기다린 잠금 (테스트가 잡은 대기 행)").containsOnly("waitlist");
    assertThat(tablesOf(bothBlockedOn))
        .as("취소(대기 행)와 배정(users)이 기다린 잠금")
        .containsExactlyInAnyOrder("waitlist", "users");
    assertThat(assignmentFailure).as("배정 쪽 예외").isNull();
    assertThat(cancelFailure).as("취소 쪽 예외").isNull();
    assertThat(counts).containsExactlyInAnyOrderEntriesOf(Map.of(CANCELLED, 1));
    assertThat(attempts)
        .as("배정 시도별 (후보, 잠금 뒤 1순위, 바뀐 행 수)")
        .containsExactly(new Assignment(first, second, 0), new Assignment(second, second, 1));
    assertThat(waitlistStatus(first)).isEqualTo(CANCELLED);
    assertThat(waitlistStatus(second)).isEqualTo("OFFERED");
    assertThat(successionHeldWaitlistIds(slotId)).containsExactly(second);
    assertThat(slotCounters(slotId)).containsExactly(0, 0);
  }

  /** 2c-3. 순서를 고정하지 않고 1순위의 취소와 배정을 한 번에 출발시켜 여러 번 반복한다. 어느 쪽이 몇 번 이겼는지는 로그로 남긴다. */
  @Test
  @DisplayName("1순위의 취소와 배정이 동시에 오면 교착 없이 취소가 이기면 2순위가, 배정이 이기면 1순위가 OFFERED다")
  void cancelAndAssignmentRaceNeverDeadlocks() throws Exception {
    Map<String, Integer> winners = new ConcurrentHashMap<>();
    for (int round = 0; round < RACE_ROUNDS; round++) {
      Long slotId = insertSlotWithPendingSeat();
      Long firstUserId = insertUser();
      Long first = insertWaitlist(firstUserId, slotId);
      Long second = insertWaitlist(insertUser(), slotId);
      Map<String, Integer> counts = new ConcurrentHashMap<>();
      List<List<Assignment>> attemptsHolder = new ArrayList<>();
      CountDownLatch ready = new CountDownLatch(2);
      CountDownLatch start = new CountDownLatch(1);
      Future<?> cancelling;
      Future<?> assigning;
      try {
        cancelling =
            executor.submit(startTogether(ready, start, () -> cancel(firstUserId, first, counts)));
        assigning =
            executor.submit(
                startTogether(ready, start, () -> attemptsHolder.add(assignWithOneRetry(slotId))));
        assertThat(ready.await(TIMEOUT_SECONDS, TimeUnit.SECONDS)).isTrue();
        start.countDown();
      } finally {
        start.countDown();
      }
      assertThat(failureOf(cancelling)).as("round %d 취소 쪽 예외", round).isNull();
      assertThat(failureOf(assigning)).as("round %d 배정 쪽 예외", round).isNull();

      List<Assignment> attempts = attemptsHolder.get(0);
      Assignment last = attempts.get(attempts.size() - 1);
      assertThat(last.updatedRows()).as("round %d 배정 %s", round, attempts).isEqualTo(1);
      if (counts.containsKey(CANCELLED)) {
        assertThat(counts)
            .as("round %d", round)
            .containsExactlyInAnyOrderEntriesOf(Map.of(CANCELLED, 1));
        assertThat(last.pickedId()).as("round %d 배정 대상", round).isEqualTo(second);
        assertThat(waitlistStatus(first)).isEqualTo(CANCELLED);
        assertThat(waitlistStatus(second)).isEqualTo("OFFERED");
        assertThat(successionHeldWaitlistIds(slotId)).containsExactly(second);
        winners.merge(attempts.size() == 1 ? "cancel" : "cancel(retried)", 1, Integer::sum);
      } else {
        assertThat(counts)
            .as("round %d", round)
            .containsExactlyInAnyOrderEntriesOf(Map.of(INVALID_STATE, 1));
        assertThat(attempts)
            .as("round %d 배정", round)
            .containsExactly(new Assignment(first, first, 1));
        assertThat(waitlistStatus(first)).isEqualTo("OFFERED");
        assertThat(waitlistStatus(second)).isEqualTo("WAITING");
        assertThat(successionHeldWaitlistIds(slotId)).containsExactly(first);
        winners.merge("assignment", 1, Integer::sum);
      }
      assertThat(slotCounters(slotId)).as("round %d 자리 수", round).containsExactly(0, 0);
    }
    log.info("cancel/assignment race rounds={} winners={}", RACE_ROUNDS, winners);
    assertThat(winners.values().stream().mapToInt(Integer::intValue).sum()).isEqualTo(RACE_ROUNDS);
  }

  /**
   * 2d. 배정이 1순위의 users와 slot을 잡은 사이 2순위가 자기 대기를 취소한다. 취소는 다른 사용자라 users에서는 기다리지 않고, 대기 행을
   * 바꾸기 전에 slot에서 기다려야 한다 (slot → 대기 행 순서). 기다리는 동안 2순위 대기 행이 잠겨 있지 않은지 NOWAIT로 확인한다.
   */
  @Test
  @DisplayName("배정이 users·slot을 잡은 사이 2순위가 취소하면 취소는 대기 행을 잠그기 전에 slot에서 기다렸다가 성공한다")
  void secondInLineCancelWaitsOnSlotBeforeWaitlistRow() throws Exception {
    Long slotId = insertSlotWithPendingSeat();
    Long first = insertWaitlist(insertUser(), slotId);
    Long secondUserId = insertUser();
    Long second = insertWaitlist(secondUserId, slotId);
    Map<String, Integer> counts = new ConcurrentHashMap<>();
    CountDownLatch locked = new CountDownLatch(1);
    Future<?> cancelling =
        executor.submit(
            () -> {
              awaitLatch(locked);
              cancel(secondUserId, second, counts);
              return null;
            });

    List<Map<String, Object>> cancelBlockedOn = new ArrayList<>();
    List<Boolean> secondRowFree = new ArrayList<>();
    Assignment assignment;
    try {
      assignment =
          transactionTemplate.execute(
              status -> {
                Candidate candidate = pickCandidate(slotId);
                lockUserThenSlot(candidate, slotId);
                locked.countDown();
                awaitLockWaits(1);
                cancelBlockedOn.addAll(lockWaitDetails());
                secondRowFree.add(isWaitlistRowFree(second));
                return assignLocked(slotId, candidate);
              });
    } finally {
      locked.countDown();
    }
    Throwable cancelFailure = failureOf(cancelling);
    log.info(
        "2d cancelBlockedOn={} secondRowFree={} assignment={} cancelFailure={}",
        cancelBlockedOn,
        secondRowFree,
        assignment,
        cancelFailure);

    assertThat(cancelFailure).as("취소 쪽 예외").isNull();
    assertThat(tablesOf(cancelBlockedOn)).as("취소가 기다린 잠금").containsOnly("slot");
    assertThat(secondRowFree).as("취소가 slot을 기다리는 동안 2순위 대기 행이 잠기지 않음").containsExactly(true);
    assertThat(assignment).isEqualTo(new Assignment(first, first, 1));
    assertThat(counts).containsExactlyInAnyOrderEntriesOf(Map.of(CANCELLED, 1));
    assertThat(waitlistStatus(first)).isEqualTo("OFFERED");
    assertThat(waitlistStatus(second)).isEqualTo(CANCELLED);
    assertThat(successionHeldWaitlistIds(slotId)).containsExactly(first);
    assertThat(slotCounters(slotId)).containsExactly(0, 0);
  }

  /** 3a. 취소가 users를 잡고 있으므로 같은 사용자의 다른 슬롯 등록은 users에서 기다리고, 취소가 커밋된 뒤의 활성 대기 수로 판정한다. */
  @Test
  @DisplayName("활성 대기 3건 중 1건의 취소가 커밋 전이면 다른 슬롯 등록은 users에서 기다렸다가 성공하고 활성 대기는 3건이다")
  void registerWaitsOnUsersForCancelAndSucceeds() throws Exception {
    LimitCase limitCase = insertThreeWaitlistsAndFourthSlot();
    Map<String, Integer> counts = new ConcurrentHashMap<>();
    CountDownLatch cancelledUncommitted = new CountDownLatch(1);
    CountDownLatch commitCancel = new CountDownLatch(1);
    Future<?> cancelling =
        executor.submit(
            () -> {
              transactionTemplate.executeWithoutResult(
                  status -> {
                    cancel(limitCase.userId(), limitCase.cancelTarget(), counts);
                    cancelledUncommitted.countDown();
                    awaitLatch(commitCancel);
                  });
              return null;
            });
    List<Map<String, Object>> registerBlockedOn = new ArrayList<>();
    try {
      assertThat(cancelledUncommitted.await(TIMEOUT_SECONDS, TimeUnit.SECONDS)).isTrue();
      log.info("3a locks held by uncommitted cancel={}", heldLocks());
      Future<?> registering =
          executor.submit(() -> register(limitCase.userId(), limitCase.fourthSlotId(), counts));
      awaitLockWaits(1);
      registerBlockedOn.addAll(lockWaitDetails());
      assertThat(registering.isDone()).as("취소 커밋 전 등록 종료").isFalse();
      commitCancel.countDown();
      cancelling.get(TIMEOUT_SECONDS, TimeUnit.SECONDS);
      registering.get(TIMEOUT_SECONDS, TimeUnit.SECONDS);
    } finally {
      commitCancel.countDown();
    }
    log.info("3a registerBlockedOn={}", registerBlockedOn);

    assertThat(tablesOf(registerBlockedOn)).as("등록이 기다린 잠금").containsOnly("users");
    assertThat(counts).containsExactlyInAnyOrderEntriesOf(Map.of(CANCELLED, 1, REGISTERED, 1));
    assertThat(activeWaitlists(limitCase.userId())).isEqualTo(3);
    assertThat(waitlistStatus(limitCase.cancelTarget())).isEqualTo(CANCELLED);
  }

  @Test
  @DisplayName("활성 대기 3건 중 1건의 취소가 커밋된 뒤면 다른 슬롯 등록은 성공하고 활성 대기는 3건이다")
  void registerAfterCancelCommitSucceeds() throws Exception {
    LimitCase limitCase = insertThreeWaitlistsAndFourthSlot();
    Map<String, Integer> counts = new ConcurrentHashMap<>();
    CountDownLatch cancelCommitted = new CountDownLatch(1);
    Future<?> cancelling =
        executor.submit(
            () -> {
              cancel(limitCase.userId(), limitCase.cancelTarget(), counts);
              cancelCommitted.countDown();
              return null;
            });
    Future<?> registering =
        executor.submit(
            () -> {
              awaitLatch(cancelCommitted);
              register(limitCase.userId(), limitCase.fourthSlotId(), counts);
              return null;
            });
    cancelling.get(TIMEOUT_SECONDS, TimeUnit.SECONDS);
    registering.get(TIMEOUT_SECONDS, TimeUnit.SECONDS);

    assertThat(counts).containsExactlyInAnyOrderEntriesOf(Map.of(CANCELLED, 1, REGISTERED, 1));
    assertThat(activeWaitlists(limitCase.userId())).isEqualTo(3);
  }

  /** 순서를 고정하지 않고 한 번에 출발시켜 여러 번 반복한다. 어느 결과가 몇 번 나왔는지는 로그로 남긴다. */
  @Test
  @DisplayName("활성 대기 3건 사용자의 취소와 다른 슬롯 등록이 동시에 오면 어떤 순서로 끝나도 활성 대기는 3건 이하다")
  void cancelAndRegisterRaceKeepsLimit() throws Exception {
    Map<String, Integer> registerOutcomes = new ConcurrentHashMap<>();
    for (int round = 0; round < RACE_ROUNDS; round++) {
      LimitCase limitCase = insertThreeWaitlistsAndFourthSlot();
      Map<String, Integer> counts = new ConcurrentHashMap<>();
      CountDownLatch ready = new CountDownLatch(2);
      CountDownLatch start = new CountDownLatch(1);
      List<Future<?>> futures = new ArrayList<>();
      try {
        futures.add(
            executor.submit(
                startTogether(
                    ready,
                    start,
                    () -> cancel(limitCase.userId(), limitCase.cancelTarget(), counts))));
        futures.add(
            executor.submit(
                startTogether(
                    ready,
                    start,
                    () -> register(limitCase.userId(), limitCase.fourthSlotId(), counts))));
        assertThat(ready.await(TIMEOUT_SECONDS, TimeUnit.SECONDS)).isTrue();
        start.countDown();
        for (Future<?> future : futures) {
          future.get(TIMEOUT_SECONDS, TimeUnit.SECONDS);
        }
      } finally {
        start.countDown();
      }

      assertThat(counts.get(CANCELLED)).as("round %d 취소", round).isEqualTo(1);
      String registerOutcome =
          counts.keySet().stream().filter(key -> !key.equals(CANCELLED)).findFirst().orElseThrow();
      assertThat(registerOutcome)
          .as("round %d 등록 결과", round)
          .isIn(REGISTERED, "WAITLIST_LIMIT_EXCEEDED");
      int active = activeWaitlists(limitCase.userId());
      assertThat(active).as("round %d 활성 대기", round).isLessThanOrEqualTo(3);
      assertThat(active).isEqualTo(registerOutcome.equals(REGISTERED) ? 3 : 2);
      registerOutcomes.merge(registerOutcome, 1, Integer::sum);
    }
    log.info("cancel/register race rounds={} registerOutcomes={}", RACE_ROUNDS, registerOutcomes);
    assertThat(registerOutcomes.values().stream().mapToInt(Integer::intValue).sum())
        .isEqualTo(RACE_ROUNDS);
  }

  /**
   * 3d. 같은 사용자가 대기를 취소하면서 같은 슬롯에 다시 등록한다. 취소를 중간에 세우려고 테스트가 대기 행을 먼저 잠가 둔다.
   *
   * <p>취소가 users·slot을 쥔 채 조건부 UPDATE에서 기다리는 사이 등록이 오면 등록은 users에서 기다린다. 취소에서 users 잠금이 빠지면
   * 취소는 slot만 쥐고, 등록은 users를 쥔 채 slot을 기다리며, 취소의 UPDATE가 users에 S 잠금을 잡으려 해 교착이 생긴다.
   */
  @Test
  @DisplayName("같은 사용자가 대기 취소 중 같은 슬롯에 다시 등록하면 교착 없이 등록은 users에서 기다렸다가 새 대기로 성공한다")
  void reRegisterSameSlotWaitsOnUsersForCancel() throws Exception {
    Long userId = insertUser();
    Long slotId = insertFullSlot();
    Long old = insertWaitlist(userId, slotId);
    Map<String, Integer> counts = new ConcurrentHashMap<>();
    CountDownLatch startCancel = new CountDownLatch(1);
    CountDownLatch startRegister = new CountDownLatch(1);
    Future<?> cancelling =
        executor.submit(
            () -> {
              awaitLatch(startCancel);
              cancel(userId, old, counts);
              return null;
            });
    Future<?> registering =
        executor.submit(
            () -> {
              awaitLatch(startRegister);
              register(userId, slotId, counts);
              return null;
            });

    List<Map<String, Object>> cancelBlockedOn = new ArrayList<>();
    List<Map<String, Object>> bothBlockedOn = new ArrayList<>();
    try {
      transactionTemplate.executeWithoutResult(
          status -> {
            jdbcTemplate.queryForObject(
                "SELECT id FROM waitlist WHERE id = ? FOR UPDATE", Long.class, old);
            startCancel.countDown();
            awaitLockWaits(1);
            cancelBlockedOn.addAll(lockWaitDetails());
            startRegister.countDown();
            awaitLockWaits(2);
            bothBlockedOn.addAll(lockWaitDetails());
          });
    } finally {
      startCancel.countDown();
      startRegister.countDown();
    }
    Throwable cancelFailure = failureOf(cancelling);
    Throwable registerFailure = failureOf(registering);
    log.info(
        "3d cancelBlockedOn={} bothBlockedOn={} cancelFailure={} registerFailure={} counts={}",
        cancelBlockedOn,
        bothBlockedOn,
        cancelFailure,
        registerFailure,
        counts);

    assertThat(tablesOf(cancelBlockedOn)).as("취소가 기다린 잠금 (테스트가 잡은 대기 행)").containsOnly("waitlist");
    assertThat(tablesOf(bothBlockedOn))
        .as("취소(대기 행)와 등록(users)이 기다린 잠금")
        .containsExactlyInAnyOrder("waitlist", "users");
    assertThat(cancelFailure).as("취소 쪽 예외").isNull();
    assertThat(registerFailure).as("등록 쪽 예외").isNull();
    assertThat(counts).containsExactlyInAnyOrderEntriesOf(Map.of(CANCELLED, 1, REGISTERED, 1));
    assertThat(waitlistStatus(old)).isEqualTo(CANCELLED);
    assertThat(activeWaitlists(userId)).isEqualTo(1);
    assertThat(
            jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM waitlist WHERE user_id = ? AND slot_id = ? AND status = 'WAITING'",
                Integer.class,
                userId,
                slotId))
        .isEqualTo(1);
  }

  /**
   * #70 승계 배정이 따라야 할 잠금 순서를 흉내 낸 것이다. 실제 #70 코드가 아니다 (#70이 아직 없음).
   *
   * <p>ADR 63·64의 users → slot → 대기 행 순서를 지킨다. 잠그지 않고 1순위 후보를 읽은 뒤 그 후보의 users, slot을 차례로 잠그고, 1순위를
   * 잠금 조회로 다시 골라 후보와 같은지 본다. 다르면(잠금을 기다리는 사이 후보가 취소됨) 아무것도 바꾸지 않고 그 결과를 돌려준다. 같으면 조건부
   * UPDATE로 OFFERED로 바꾸고 승계 HELD를 만들고 pending_assignment를 줄이고 이력을 남긴다. 같은 날 한도(SKIPPED_LIMIT), 알림,
   * outbox는 흉내 내지 않는다. 다시 시도는 {@link #assignWithOneRetry}가 새 트랜잭션으로 한 번만 한다.
   */
  private Assignment assign(Long slotId) {
    Candidate candidate = pickCandidate(slotId);
    if (candidate == null) {
      return new Assignment(null, null, 0);
    }
    lockUserThenSlot(candidate, slotId);
    return assignLocked(slotId, candidate);
  }

  /** 흉내 낸 배정의 1단계: 잠그지 않고 1순위 WAITING을 후보로 읽는다. */
  private Candidate pickCandidate(Long slotId) {
    List<Candidate> candidates =
        jdbcTemplate.query(
            "SELECT id, user_id FROM waitlist WHERE slot_id = ? AND status = 'WAITING' "
                + "ORDER BY created_at, id LIMIT 1",
            (rs, rowNum) -> new Candidate(rs.getLong(1), rs.getLong(2)),
            slotId);
    return candidates.isEmpty() ? null : candidates.get(0);
  }

  /** 흉내 낸 배정의 2단계: 후보의 users, slot 순서로 잠근다. */
  private void lockUserThenSlot(Candidate candidate, Long slotId) {
    jdbcTemplate.queryForObject(
        "SELECT id FROM users WHERE id = ? FOR UPDATE", Long.class, candidate.userId());
    jdbcTemplate.queryForObject("SELECT id FROM slot WHERE id = ? FOR UPDATE", Long.class, slotId);
  }

  /** 흉내 낸 배정의 3단계 이후: users·slot을 잠근 트랜잭션 안에서 부른다. */
  private Assignment assignLocked(Long slotId, Candidate candidate) {
    List<Long> picked =
        jdbcTemplate.queryForList(
            "SELECT id FROM waitlist WHERE slot_id = ? AND status = 'WAITING' "
                + "ORDER BY created_at, id LIMIT 1 FOR UPDATE",
            Long.class,
            slotId);
    Long pickedId = picked.isEmpty() ? null : picked.get(0);
    if (!candidate.waitlistId().equals(pickedId)) {
      return new Assignment(candidate.waitlistId(), pickedId, 0);
    }
    int updated =
        jdbcTemplate.update(
            "UPDATE waitlist SET status = 'OFFERED', offered_at = NOW(6) "
                + "WHERE id = ? AND status = 'WAITING'",
            pickedId);
    if (updated == 0) {
      return new Assignment(candidate.waitlistId(), pickedId, 0);
    }
    String reservationNo = "FP-SUCC-" + UUID.randomUUID().toString().substring(0, 8);
    jdbcTemplate.update(
        "INSERT INTO reservation "
            + "(reservation_no, user_id, slot_id, type, waitlist_id, expires_at, status) "
            + "SELECT ?, user_id, slot_id, 'SUCCESSION', id, NOW(6) + INTERVAL 10 MINUTE, 'HELD' "
            + "FROM waitlist WHERE id = ?",
        reservationNo,
        pickedId);
    assertThat(
            jdbcTemplate.update(
                "UPDATE slot SET pending_assignment = pending_assignment - 1 "
                    + "WHERE id = ? AND pending_assignment > 0",
                slotId))
        .isEqualTo(1);
    jdbcTemplate.update(
        "INSERT INTO status_history (target_type, target_id, from_status, to_status) "
            + "VALUES ('WAITLIST', ?, 'WAITING', 'OFFERED')",
        pickedId);
    jdbcTemplate.update(
        "INSERT INTO status_history (target_type, target_id, from_status, to_status) "
            + "SELECT 'RESERVATION', id, NULL, 'HELD' FROM reservation WHERE reservation_no = ?",
        reservationNo);
    return new Assignment(candidate.waitlistId(), pickedId, updated);
  }

  /** 흉내 낸 배정을 트랜잭션 하나로 실행하고, 후보가 바뀌어 아무것도 바꾸지 않았으면 새 트랜잭션으로 한 번만 다시 시도한다. */
  private List<Assignment> assignWithOneRetry(Long slotId) {
    List<Assignment> attempts = new ArrayList<>();
    Assignment attempt = transactionTemplate.execute(status -> assign(slotId));
    attempts.add(attempt);
    if (attempt.updatedRows() == 0 && attempt.candidateId() != null) {
      attempts.add(transactionTemplate.execute(status -> assign(slotId)));
    }
    return attempts;
  }

  /** 다른 트랜잭션에서 대기 행을 NOWAIT로 잠가 보고 바로 놓는다. 누가 잡고 있으면 false. */
  private boolean isWaitlistRowFree(Long waitlistId) {
    Future<Boolean> probe =
        executor.submit(
            () -> {
              try {
                return transactionTemplate.execute(
                    status -> {
                      jdbcTemplate.queryForObject(
                          "SELECT id FROM waitlist WHERE id = ? FOR UPDATE NOWAIT",
                          Long.class,
                          waitlistId);
                      return true;
                    });
              } catch (DataAccessException e) {
                log.info("waitlist row {} is locked: {}", waitlistId, e.getMessage());
                return false;
              }
            });
    try {
      return probe.get(TIMEOUT_SECONDS, TimeUnit.SECONDS);
    } catch (Exception e) {
      throw new IllegalStateException("대기 행 잠금 확인이 실패했다", e);
    }
  }

  private void cancel(Long userId, Long waitlistId, Map<String, Integer> counts) {
    try {
      waitlistService.cancel(userId, waitlistId);
      counts.merge(CANCELLED, 1, Integer::sum);
    } catch (BusinessException e) {
      counts.merge(e.getErrorCode().name(), 1, Integer::sum);
    }
  }

  private void register(Long userId, Long slotId, Map<String, Integer> counts) {
    try {
      waitlistService.register(userId, slotId);
      counts.merge(REGISTERED, 1, Integer::sum);
    } catch (BusinessException e) {
      counts.merge(e.getErrorCode().name(), 1, Integer::sum);
    }
  }

  /** 작업이 끝나기를 기다려, 업무 오류가 아닌 예외(교착 등)로 끝났으면 그 예외를 돌려준다. */
  private static Throwable failureOf(Future<?> future) throws Exception {
    try {
      future.get(TIMEOUT_SECONDS, TimeUnit.SECONDS);
      return null;
    } catch (ExecutionException e) {
      return e.getCause();
    }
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

  /** 기다리는 잠금이 걸린 테이블·인덱스·잠금 종류. */
  private List<Map<String, Object>> lockWaitDetails() {
    return rootJdbcTemplate.queryForList(
        "SELECT l.OBJECT_NAME, l.INDEX_NAME, l.LOCK_TYPE, l.LOCK_MODE, l.LOCK_DATA "
            + "FROM performance_schema.data_lock_waits w "
            + "JOIN performance_schema.data_locks l "
            + "ON l.ENGINE_LOCK_ID = w.REQUESTING_ENGINE_LOCK_ID");
  }

  /** 모든 트랜잭션이 잡고 있는 행 잠금(테이블 잠금 제외). */
  private List<Map<String, Object>> heldLocks() {
    return rootJdbcTemplate.queryForList(
        "SELECT OBJECT_NAME, INDEX_NAME, LOCK_MODE, LOCK_STATUS, LOCK_DATA "
            + "FROM performance_schema.data_locks WHERE LOCK_TYPE = 'RECORD'");
  }

  private static List<String> tablesOf(List<Map<String, Object>> lockWaits) {
    return lockWaits.stream().map(row -> (String) row.get("OBJECT_NAME")).toList();
  }

  /** docs/erd.md 정합성 검사 쿼리 ①·②·③. */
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
  }

  private void deleteAll() {
    for (String table :
        List.of(
            "status_history", "reservation", "waitlist", "slot", "space", "facility", "users")) {
      jdbcTemplate.update("DELETE FROM " + table);
    }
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
    String email = "cancel-" + UUID.randomUUID() + "@example.com";
    jdbcTemplate.update(
        "INSERT INTO users (email, password_hash, name, terms_agreed_at) "
            + "VALUES (?, 'hash', '김민수', NOW(6))",
        email);
    return jdbcTemplate.queryForObject("SELECT id FROM users WHERE email = ?", Long.class, email);
  }

  /** 다른 사람이 정원 1자리를 확정한 슬롯. 날짜는 슬롯마다 하루씩 뒤로 간다. */
  private Long insertFullSlot() {
    Long slotId = insertSlot(0, 0);
    jdbcTemplate.update(
        "INSERT INTO reservation (reservation_no, user_id, slot_id, type, expires_at, status) "
            + "VALUES (?, ?, ?, 'NORMAL', NOW(6) + INTERVAL 10 MINUTE, 'CONFIRMED')",
        "FP-TEST-" + UUID.randomUUID().toString().substring(0, 8),
        insertUser(),
        slotId);
    return slotId;
  }

  /** 확정 예약이 취소되어 승계를 기다리는 자리 1개(remaining 0, pending_assignment 1)만 있는 슬롯. */
  private Long insertSlotWithPendingSeat() {
    return insertSlot(0, 1);
  }

  /** nextDay일 뒤 10시에 시작하는 정원 1 슬롯. 슬롯 시각은 DB 시각 기준으로 만든다. */
  private Long insertSlot(int remaining, int pendingAssignment) {
    String startAt =
        "TIMESTAMP(CURDATE()) + INTERVAL %d DAY + INTERVAL 10 HOUR".formatted(nextDay++);
    jdbcTemplate.update(
        "INSERT INTO slot (space_id, start_at, end_at, price, capacity, remaining, pending_assignment) "
            + "VALUES (?, %1$s, %1$s + INTERVAL 2 HOUR, 6000, 1, ?, ?)".formatted(startAt),
        spaceId,
        remaining,
        pendingAssignment);
    return jdbcTemplate.queryForObject("SELECT MAX(id) FROM slot", Long.class);
  }

  private Long insertWaitlist(Long userId, Long slotId) {
    jdbcTemplate.update(
        "INSERT INTO waitlist (user_id, slot_id, status) VALUES (?, ?, 'WAITING')", userId, slotId);
    return jdbcTemplate.queryForObject("SELECT MAX(id) FROM waitlist", Long.class);
  }

  /** 마감 슬롯 3곳에 WAITING 대기 3건을 가진 사용자와, 그 사용자가 새로 등록할 네 번째 마감 슬롯. */
  private LimitCase insertThreeWaitlistsAndFourthSlot() {
    Long userId = insertUser();
    Long cancelTarget = insertWaitlist(userId, insertFullSlot());
    insertWaitlist(userId, insertFullSlot());
    insertWaitlist(userId, insertFullSlot());
    return new LimitCase(userId, cancelTarget, insertFullSlot());
  }

  private String waitlistStatus(Long waitlistId) {
    return jdbcTemplate.queryForObject(
        "SELECT status FROM waitlist WHERE id = ?", String.class, waitlistId);
  }

  private int activeWaitlists(Long userId) {
    return jdbcTemplate.queryForObject(
        "SELECT COUNT(*) FROM waitlist WHERE user_id = ? AND status IN ('WAITING', 'OFFERED')",
        Integer.class,
        userId);
  }

  private List<Long> successionHeldWaitlistIds(Long slotId) {
    return jdbcTemplate.queryForList(
        "SELECT waitlist_id FROM reservation "
            + "WHERE slot_id = ? AND type = 'SUCCESSION' AND status = 'HELD'",
        Long.class,
        slotId);
  }

  /** 대기 1건의 상태 이력 "from->to". 시드로 넣은 대기는 생성 이력이 없다. */
  private List<String> histories(Long waitlistId) {
    return jdbcTemplate.queryForList(
        "SELECT CONCAT(from_status, '->', to_status) FROM status_history "
            + "WHERE target_type = 'WAITLIST' AND target_id = ? ORDER BY id",
        String.class,
        waitlistId);
  }

  /** [remaining, pending_assignment] */
  private List<Integer> slotCounters(Long slotId) {
    return jdbcTemplate.queryForObject(
        "SELECT remaining, pending_assignment FROM slot WHERE id = ?",
        (rs, rowNum) -> List.of(rs.getInt(1), rs.getInt(2)),
        slotId);
  }

  /** 흉내 낸 배정이 잠그지 않고 읽은 1순위 후보. */
  private record Candidate(Long waitlistId, Long userId) {}

  /** 흉내 낸 배정 1회: 후보, 잠근 뒤 다시 고른 1순위, OFFERED로 바꾼 행 수. */
  private record Assignment(Long candidateId, Long pickedId, int updatedRows) {}

  private record LimitCase(Long userId, Long cancelTarget, Long fourthSlotId) {}
}
