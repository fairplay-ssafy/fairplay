package com.fairplay.reservation;

import static org.assertj.core.api.Assertions.assertThat;

import com.fairplay.TestcontainersConfiguration;
import com.fairplay.global.error.BusinessException;
import com.fairplay.reservation.dto.CancelReservationResponse;
import com.fairplay.reservation.dto.HandOver;
import com.fairplay.reservation.dto.HoldResult;
import com.fairplay.waitlist.WaitlistService;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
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
 * 무료 일반 예약 즉시 확정 동시성 테스트 (docs/api-spec.md 5번, #177).
 *
 * <p>무료 슬롯(price 0)의 hold는 유료와 같은 잠금·한도·정원 검사와 자리 차감을 거쳐 바로 CONFIRMED를 만든다. 그래서 유료 임시 예약
 * (ReservationHoldConcurrencyTest)과 같은 경합에서 같은 결과가 나오되, 예약은 CONFIRMED(기한 NULL)이고 payment·outbox는 0건이어야
 * 한다. 무료 확정 예약의 취소는 결제 없이 유료 확정 취소(ReservationCancelConcurrencyTest)와 같은 users → slot 순서로 잠근다.
 *
 * <ul>
 *   <li>요청을 한꺼번에 출발시킨 뒤, 경합 행을 테스트가 먼저 잠가 모든 요청이 DB에서 잠금을 기다리는 것(performance_schema)을 확인하고
 *       놓는다. 순서를 고정하지 않는 경합은 여러 번 반복한다.
 *   <li>교착은 각 스레드의 예외와 InnoDB 교착 카운터(INNODB_METRICS lock_deadlocks)로 확인한다.
 *   <li>끝날 때마다 docs/erd.md 정합성 검사 ①~④가 0행인지 본다. 테스트 설정은 스케줄링과 Kafka 리스너를 끄므로 outbox 행은
 *       PENDING으로 남는다.
 * </ul>
 */
@SpringBootTest(properties = "spring.datasource.hikari.maximum-pool-size=30")
@Import(TestcontainersConfiguration.class)
class FreeReservationConcurrencyTest {

  private static final Logger log = LoggerFactory.getLogger(FreeReservationConcurrencyTest.class);
  private static final long TIMEOUT_SECONDS = 30;
  private static final long POLL_MILLIS = 100;
  private static final String LOCK_SLOT = "SELECT id FROM slot WHERE id = ? FOR UPDATE";
  private static final String LOCK_USER = "SELECT id FROM users WHERE id = ? FOR UPDATE";
  private static final String X_ROW = "X,REC_NOT_GAP";
  private static final String CREATED = "CREATED";
  private static final String EXISTING = "EXISTING";
  private static final String CANCELLED = "CANCELLED";
  private static final String REGISTERED = "REGISTERED";
  private static final int CAPACITY = 3;
  private static final int CROWD = 20;
  private static final int DUPLICATE_CALLS = 10;
  private static final int RACE_ROUNDS = 30;

  @Autowired ReservationService reservationService;
  @Autowired WaitlistService waitlistService;
  @Autowired TransactionTemplate transactionTemplate;
  @Autowired JdbcTemplate jdbcTemplate;
  @Autowired MySQLContainer<?> mysqlContainer;

  private JdbcTemplate rootJdbcTemplate;
  private ExecutorService executor;
  private Long spaceId;
  private int nextDay;
  private long deadlocksBefore;

  @BeforeEach
  void setUp() {
    // 잠금 대기 조회(performance_schema)는 일반 사용자에게 권한이 없다. Testcontainers의 root 비밀번호는 일반 사용자와 같다.
    rootJdbcTemplate =
        new JdbcTemplate(
            new DriverManagerDataSource(
                mysqlContainer.getJdbcUrl(), "root", mysqlContainer.getPassword()));
    deleteAll();
    spaceId = insertFreeSpace();
    nextDay = 1;
    executor = Executors.newFixedThreadPool(CROWD);
    // 카운터가 꺼져 있으면 교착 0 확인이 늘 통과하므로 켜져 있는지 먼저 본다
    assertThat(
            rootJdbcTemplate.queryForObject(
                "SELECT STATUS FROM information_schema.INNODB_METRICS WHERE NAME = 'lock_deadlocks'",
                String.class))
        .isEqualTo("enabled");
    deadlocksBefore = deadlockCount();
  }

  /** 정합성 검사 뒤에, 컨텍스트를 함께 쓰는 다른 테스트가 slot·users를 지울 수 있게 행을 남기지 않는다. */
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

  // ---------------------------------------------------------------------------------------------
  // 1. 무료 hold 경합
  // ---------------------------------------------------------------------------------------------

  @Test
  @DisplayName("정원 3 무료 슬롯에 20명이 동시에 요청하면 3명만 CONFIRMED이고 17명은 SLOT_FULL이며 결제·이벤트는 0건이다")
  void onlyCapacityUsersConfirmFreeSlot() throws Exception {
    Long slotId = insertFreeSlot(nextDay++, 10, CAPACITY);
    List<HoldRequest> requests = new ArrayList<>();
    for (int i = 0; i < CROWD; i++) {
      requests.add(new HoldRequest(insertUser(), slotId));
    }

    Outcomes outcomes = holdConcurrently(requests, LOCK_SLOT, slotId);

    assertThat(outcomes.counts())
        .containsExactlyInAnyOrderEntriesOf(
            Map.of(CREATED, CAPACITY, "SLOT_FULL", CROWD - CAPACITY));
    assertThat(slotCounters(slotId)).as("[remaining, pending_assignment]").containsExactly(0, 0);
    List<Long> reservationIds = assertOnlyConfirmedReservations(List.of(slotId), CAPACITY);
    assertThat(outcomes.reservationIds()).containsExactlyInAnyOrderElementsOf(reservationIds);
    assertThat(
            jdbcTemplate.queryForObject(
                "SELECT COUNT(DISTINCT user_id) FROM reservation WHERE slot_id = ?",
                Integer.class,
                slotId))
        .as("확정 예약의 사용자 수")
        .isEqualTo(CAPACITY);
    assertNoPaymentOrEvent();
  }

  @Test
  @DisplayName("같은 사용자가 같은 무료 슬롯을 동시에 10번 요청하면 확정 예약·이력은 1건이고 9번은 그 예약을 돌려받는다")
  void duplicateFreeRequestsReturnSameReservation() throws Exception {
    Long userId = insertUser();
    Long slotId = insertFreeSlot(nextDay++, 10, DUPLICATE_CALLS);
    List<HoldRequest> requests =
        Collections.nCopies(DUPLICATE_CALLS, new HoldRequest(userId, slotId));

    Outcomes outcomes = holdConcurrently(requests, LOCK_USER, userId);

    assertThat(outcomes.counts())
        .containsExactlyInAnyOrderEntriesOf(Map.of(CREATED, 1, EXISTING, DUPLICATE_CALLS - 1));
    assertThat(remaining(slotId)).isEqualTo(DUPLICATE_CALLS - 1);
    List<Long> reservationIds = assertOnlyConfirmedReservations(List.of(slotId), 1);
    assertThat(outcomes.reservationIds())
        .hasSize(DUPLICATE_CALLS)
        .containsOnly(reservationIds.getFirst());
    assertNoPaymentOrEvent();
  }

  @Test
  @DisplayName("같은 사용자가 같은 날 무료 슬롯 2개를 동시에 요청하면 1건만 CONFIRMED이고 나머지는 DAILY_LIMIT_EXCEEDED다")
  void onlyOneFreeSlotPerDateIsConfirmed() throws Exception {
    Long userId = insertUser();
    int day = nextDay++;
    Long morningSlotId = insertFreeSlot(day, 10, 1);
    Long eveningSlotId = insertFreeSlot(day, 18, 1);

    Outcomes outcomes =
        holdConcurrently(
            List.of(new HoldRequest(userId, morningSlotId), new HoldRequest(userId, eveningSlotId)),
            LOCK_USER,
            userId);

    assertThat(outcomes.counts())
        .containsExactlyInAnyOrderEntriesOf(Map.of(CREATED, 1, "DAILY_LIMIT_EXCEEDED", 1));
    Long reservationId =
        assertOnlyConfirmedReservations(List.of(morningSlotId, eveningSlotId), 1).getFirst();
    assertThat(outcomes.reservationIds()).containsExactly(reservationId);
    Long confirmedSlotId =
        jdbcTemplate.queryForObject(
            "SELECT slot_id FROM reservation WHERE id = ?", Long.class, reservationId);
    Long rejectedSlotId = confirmedSlotId.equals(morningSlotId) ? eveningSlotId : morningSlotId;
    assertThat(remaining(confirmedSlotId)).isZero();
    assertThat(remaining(rejectedSlotId)).as("실패한 슬롯의 자리").isEqualTo(1);
    assertNoPaymentOrEvent();
  }

  // ---------------------------------------------------------------------------------------------
  // 2. 무료 확정 취소 vs 같은 슬롯의 다른 사람 대기 등록
  // ---------------------------------------------------------------------------------------------

  /** 2-1. 등록이 끝까지 실행된 뒤 커밋 전이다. 무료 확정 취소는 slot에서 기다렸다가 성공하고, 커밋된 등록을 보아 WAITLIST다. */
  @Test
  @DisplayName("같은 슬롯의 다른 사람 대기 등록이 커밋 전이면 무료 확정 취소는 slot에서 기다렸다가 성공하고 handOver는 WAITLIST, 환불액 0이다")
  void freeCancelWaitsOnSlotForRegisterAndHandsOverToWaitlist() throws Exception {
    CancelCase c = insertCancelCase();
    Map<String, Integer> counts = new ConcurrentHashMap<>();
    List<CancelReservationResponse> responses = new CopyOnWriteArrayList<>();
    CountDownLatch registeredUncommitted = new CountDownLatch(1);
    CountDownLatch commitRegister = new CountDownLatch(1);
    Future<?> registering =
        executor.submit(
            () -> {
              transactionTemplate.executeWithoutResult(
                  status -> {
                    register(c.waiterId(), c.slotId(), counts);
                    registeredUncommitted.countDown();
                    awaitLatch(commitRegister);
                  });
              return null;
            });
    List<Map<String, Object>> cancelBlockedOn = new ArrayList<>();
    try {
      assertThat(registeredUncommitted.await(TIMEOUT_SECONDS, TimeUnit.SECONDS)).isTrue();
      Future<?> cancelling =
          executor.submit(() -> cancel(c.ownerId(), c.reservationId(), counts, responses));
      awaitLockWaits(1);
      cancelBlockedOn.addAll(lockWaitDetails());
      assertThat(cancelling.isDone()).as("등록 커밋 전 취소 종료").isFalse();
      commitRegister.countDown();
      registering.get(TIMEOUT_SECONDS, TimeUnit.SECONDS);
      cancelling.get(TIMEOUT_SECONDS, TimeUnit.SECONDS);
    } finally {
      commitRegister.countDown();
    }
    log.info("2-1 cancelBlockedOn={} responses={}", cancelBlockedOn, responses);

    assertThat(waitsOf(cancelBlockedOn)).as("취소가 기다린 잠금").containsExactly("slot:" + X_ROW);
    assertThat(counts).containsExactlyInAnyOrderEntriesOf(Map.of(REGISTERED, 1, CANCELLED, 1));
    assertThat(responses).hasSize(1);
    assertThat(responses.getFirst().handOver()).as("등록이 먼저 커밋됨").isEqualTo(HandOver.WAITLIST);
    assertFreeCancelledOnce(c, responses.getFirst());
  }

  /** 2-2. 무료 확정 취소가 끝까지 실행된 뒤 커밋 전이다. 다른 사람의 대기 등록은 slot에서 기다렸다가 성공하고, 취소 시점에는 대기가 없어 OPEN이다. */
  @Test
  @DisplayName("같은 슬롯의 무료 확정 취소가 커밋 전이면 다른 사람 대기 등록은 slot에서 기다렸다가 성공하고 취소의 handOver는 OPEN이다")
  void registerWaitsOnSlotForFreeCancel() throws Exception {
    CancelCase c = insertCancelCase();
    Map<String, Integer> counts = new ConcurrentHashMap<>();
    List<CancelReservationResponse> responses = new CopyOnWriteArrayList<>();
    CountDownLatch cancelledUncommitted = new CountDownLatch(1);
    CountDownLatch commitCancel = new CountDownLatch(1);
    Future<?> cancelling =
        executor.submit(
            () -> {
              transactionTemplate.executeWithoutResult(
                  status -> {
                    cancel(c.ownerId(), c.reservationId(), counts, responses);
                    cancelledUncommitted.countDown();
                    awaitLatch(commitCancel);
                  });
              return null;
            });
    List<Map<String, Object>> registerBlockedOn = new ArrayList<>();
    try {
      assertThat(cancelledUncommitted.await(TIMEOUT_SECONDS, TimeUnit.SECONDS)).isTrue();
      Future<?> registering = executor.submit(() -> register(c.waiterId(), c.slotId(), counts));
      awaitLockWaits(1);
      registerBlockedOn.addAll(lockWaitDetails());
      assertThat(registering.isDone()).as("취소 커밋 전 등록 종료").isFalse();
      commitCancel.countDown();
      cancelling.get(TIMEOUT_SECONDS, TimeUnit.SECONDS);
      registering.get(TIMEOUT_SECONDS, TimeUnit.SECONDS);
    } finally {
      commitCancel.countDown();
    }
    log.info("2-2 registerBlockedOn={} responses={}", registerBlockedOn, responses);

    assertThat(waitsOf(registerBlockedOn)).as("등록이 기다린 잠금").containsExactly("slot:" + X_ROW);
    assertThat(counts).containsExactlyInAnyOrderEntriesOf(Map.of(CANCELLED, 1, REGISTERED, 1));
    assertThat(responses).hasSize(1);
    assertThat(responses.getFirst().handOver()).isEqualTo(HandOver.OPEN);
    assertFreeCancelledOnce(c, responses.getFirst());
  }

  /**
   * 2-3. 순서를 고정하지 않고 무료 확정 취소와 다른 사람의 대기 등록을 한 번에 출발시켜 여러 번 반복한다. 두 요청은 slot 잠금으로 차례가
   * 정해지므로 상태 이력 id 순서로 먼저 커밋된 쪽을 알 수 있다. 등록이 먼저면 WAITLIST, 취소가 먼저면 OPEN이어야 한다.
   */
  @Test
  @DisplayName(
      "같은 슬롯의 무료 확정 취소와 다른 사람 대기 등록이 동시에 오면 교착 없이 둘 다 성공하고 등록이 먼저 끝났을 때만 handOver는 WAITLIST다")
  void freeCancelAndRegisterRaceMatchesHandOver() throws Exception {
    Map<String, Integer> outcomes = new ConcurrentHashMap<>();
    for (int round = 0; round < RACE_ROUNDS; round++) {
      CancelCase c = insertCancelCase();
      Map<String, Integer> counts = new ConcurrentHashMap<>();
      List<CancelReservationResponse> responses = new CopyOnWriteArrayList<>();

      List<Throwable> failures =
          runTogether(
              List.of(
                  () -> cancel(c.ownerId(), c.reservationId(), counts, responses),
                  () -> register(c.waiterId(), c.slotId(), counts)));

      assertThat(failures).as("round %d 업무 오류가 아닌 예외(교착 등)", round).containsOnlyNulls();
      assertThat(counts)
          .as("round %d", round)
          .containsExactlyInAnyOrderEntriesOf(Map.of(CANCELLED, 1, REGISTERED, 1));
      boolean registerFirst =
          historyId("WAITLIST", waitlistIdOf(c.waiterId(), c.slotId()), "WAITING")
              < historyId("RESERVATION", c.reservationId(), CANCELLED);
      assertThat(responses).as("round %d", round).hasSize(1);
      assertThat(responses.getFirst().handOver())
          .as("round %d 등록이 먼저=%s", round, registerFirst)
          .isEqualTo(registerFirst ? HandOver.WAITLIST : HandOver.OPEN);
      assertFreeCancelledOnce(c, responses.getFirst());
      outcomes.merge(
          registerFirst ? "register-first/WAITLIST" : "cancel-first/OPEN", 1, Integer::sum);
    }
    log.info("2-3 free cancel/register race rounds={} outcomes={}", RACE_ROUNDS, outcomes);
    assertThat(outcomes.values().stream().mapToInt(Integer::intValue).sum()).isEqualTo(RACE_ROUNDS);
  }

  // ---------------------------------------------------------------------------------------------
  // 요청과 결과 집계
  // ---------------------------------------------------------------------------------------------

  /**
   * 요청을 한꺼번에 출발시키고, 모두 잠금 대기에 들어간 뒤에 경합 행의 잠금을 푼다. BusinessException만 오류 코드별로 세고, 교착 같은
   * 다른 예외는 Future.get()에서 그대로 던져 테스트를 실패시킨다.
   */
  private Outcomes holdConcurrently(List<HoldRequest> requests, String lockSql, Long lockedId)
      throws Exception {
    Map<String, Integer> counts = new ConcurrentHashMap<>();
    CountDownLatch ready = new CountDownLatch(requests.size());
    CountDownLatch start = new CountDownLatch(1);
    List<Future<Long>> futures = new ArrayList<>();
    List<Long> reservationIds = new ArrayList<>();
    try {
      for (HoldRequest request : requests) {
        futures.add(
            executor.submit(
                () -> {
                  ready.countDown();
                  awaitLatch(start);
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

  private void cancel(
      Long userId,
      Long reservationId,
      Map<String, Integer> counts,
      List<CancelReservationResponse> responses) {
    try {
      responses.add(reservationService.cancel(userId, reservationId));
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

  /** 모든 작업을 준비시킨 뒤 한 번에 출발시키고, 작업마다 업무 오류가 아닌 예외(교착 등)를 돌려준다(없으면 null). */
  private List<Throwable> runTogether(List<Runnable> works) throws Exception {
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
    List<Throwable> failures = new ArrayList<>();
    for (Future<?> future : futures) {
      Throwable failure = failureOf(future);
      if (failure != null) {
        log.warn("concurrent work failed", failure);
      }
      failures.add(failure);
    }
    return failures;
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

  // ---------------------------------------------------------------------------------------------
  // 잠금 관찰 (performance_schema, INNODB_METRICS)
  // ---------------------------------------------------------------------------------------------

  /** 잠금을 기다리는 트랜잭션이 expected개가 될 때까지 짧은 간격으로 다시 조회한다. */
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

  /** 기다리는 잠금마다 1행: 테이블·인덱스·잠금 종류. 같은 행을 여럿이 기다려도 기다리는 잠금 id로 한 번만 센다. */
  private List<Map<String, Object>> lockWaitDetails() {
    return rootJdbcTemplate.queryForList(
        "SELECT l.OBJECT_NAME, l.INDEX_NAME, l.LOCK_TYPE, l.LOCK_MODE, l.LOCK_DATA "
            + "FROM performance_schema.data_locks l "
            + "WHERE l.ENGINE_LOCK_ID IN "
            + "(SELECT w.REQUESTING_ENGINE_LOCK_ID FROM performance_schema.data_lock_waits w)");
  }

  /** "테이블:잠금 종류" */
  private static List<String> waitsOf(List<Map<String, Object>> lockWaits) {
    return lockWaits.stream()
        .map(row -> row.get("OBJECT_NAME") + ":" + row.get("LOCK_MODE"))
        .toList();
  }

  /** 서버가 시작한 뒤 InnoDB가 찾아 끊은 교착 수. */
  private long deadlockCount() {
    return rootJdbcTemplate.queryForObject(
        "SELECT COUNT FROM information_schema.INNODB_METRICS WHERE NAME = 'lock_deadlocks'",
        Long.class);
  }

  // ---------------------------------------------------------------------------------------------
  // 결과 확인
  // ---------------------------------------------------------------------------------------------

  /**
   * 슬롯들에 무료 확정 예약(NORMAL, CONFIRMED, 기한 NULL, 확정 시각 있음)이 expected건만 있고, 예약마다 생성 이력(null →
   * CONFIRMED) 1행만 있는지 확인한다. 예약 id를 돌려준다.
   */
  private List<Long> assertOnlyConfirmedReservations(List<Long> slotIds, int expected) {
    List<Map<String, Object>> reservations = new ArrayList<>();
    for (Long slotId : slotIds) {
      reservations.addAll(
          jdbcTemplate.queryForList(
              "SELECT id, type, status, expires_at, confirmed_at FROM reservation WHERE slot_id = ?",
              slotId));
    }
    assertThat(reservations).hasSize(expected);
    assertThat(reservations)
        .allSatisfy(
            row -> {
              assertThat(row.get("type")).isEqualTo("NORMAL");
              assertThat(row.get("status")).isEqualTo("CONFIRMED");
              assertThat(row.get("expires_at")).isNull();
              assertThat(row.get("confirmed_at")).isNotNull();
            });
    List<Long> reservationIds =
        reservations.stream().map(row -> ((Number) row.get("id")).longValue()).toList();

    List<Map<String, Object>> histories =
        jdbcTemplate.queryForList(
            "SELECT target_type, target_id, from_status, to_status FROM status_history");
    assertThat(histories).hasSize(expected);
    assertThat(histories)
        .allSatisfy(
            history -> {
              assertThat(history.get("target_type")).isEqualTo("RESERVATION");
              assertThat(history.get("from_status")).isNull();
              assertThat(history.get("to_status")).isEqualTo("CONFIRMED");
            });
    assertThat(histories.stream().map(h -> ((Number) h.get("target_id")).longValue()).toList())
        .containsExactlyInAnyOrderElementsOf(reservationIds);
    assertThat(new HashSet<>(reservationIds)).hasSize(expected);
    return reservationIds;
  }

  private void assertNoPaymentOrEvent() {
    assertThat(count("payment")).as("payment").isZero();
    assertThat(count("outbox")).as("outbox").isZero();
  }

  /**
   * 무료 확정 예약 1건이 정확히 1번 취소됐다: 환불액 0, 결제 행 없음, 승계 대기 자리 +1, ReservationCancelled 1건, 예약 이력 생성·취소
   * 2행, 대기 등록 WAITING 1건.
   */
  private void assertFreeCancelledOnce(CancelCase c, CancelReservationResponse response) {
    assertThat(response.reservationId()).isEqualTo(c.reservationId());
    assertThat(response.refundAmount()).as("환불액").isZero();
    assertThat(reservationStatus(c.reservationId())).isEqualTo(CANCELLED);
    assertThat(slotCounters(c.slotId()))
        .as("[remaining, pending_assignment]")
        .containsExactly(0, 1);
    assertThat(
            jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM payment p JOIN reservation r ON r.id = p.reservation_id "
                    + "WHERE r.slot_id = ?",
                Integer.class,
                c.slotId()))
        .as("payment")
        .isZero();
    assertThat(
            jdbcTemplate.queryForList(
                "SELECT event_type FROM outbox WHERE slot_id = ?", String.class, c.slotId()))
        .as("outbox")
        .containsExactly("ReservationCancelled");
    assertThat(
            jdbcTemplate.queryForList(
                "SELECT CONCAT(COALESCE(from_status, '-'), '->', to_status) FROM status_history "
                    + "WHERE target_type = 'RESERVATION' AND target_id = ? ORDER BY id",
                String.class,
                c.reservationId()))
        .containsExactly("-->CONFIRMED", "CONFIRMED->CANCELLED");
    assertThat(
            jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM waitlist WHERE user_id = ? AND slot_id = ? AND status = 'WAITING'",
                Integer.class,
                c.waiterId(),
                c.slotId()))
        .as("대기 등록")
        .isEqualTo(1);
  }

  /** docs/erd.md 정합성 검사 쿼리 ①·②·③·④. ④는 poller가 꺼져 있고 outbox 행이 1분 안에 만들어져 지워지므로 늘 0행이다. */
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

  // ---------------------------------------------------------------------------------------------
  // 데이터 준비·조회
  // ---------------------------------------------------------------------------------------------

  private void deleteAll() {
    for (String table :
        List.of(
            "notification",
            "status_history",
            "outbox",
            "payment",
            "reservation",
            "waitlist",
            "slot",
            "space",
            "facility",
            "users")) {
      jdbcTemplate.update("DELETE FROM " + table);
    }
  }

  private Long insertFreeSpace() {
    String key = UUID.randomUUID().toString().substring(0, 8);
    jdbcTemplate.update(
        "INSERT INTO facility (source_key, name, area_name, lat, lng, pay_type, source_updated_at) "
            + "VALUES (?, '무료 시설', '중구', 37.5, 127.0, 'FREE', '2026-12-01')",
        key);
    jdbcTemplate.update(
        "INSERT INTO space (facility_id, name, space_no, sport, weekday_svc_id) "
            + "SELECT id, '운동장1', 1, '운동장', ? FROM facility WHERE source_key = ?",
        key,
        key);
    return jdbcTemplate.queryForObject(
        "SELECT id FROM space WHERE weekday_svc_id = ?", Long.class, key);
  }

  private Long insertUser() {
    String email = "free-cc-" + UUID.randomUUID() + "@example.com";
    jdbcTemplate.update(
        "INSERT INTO users (email, password_hash, name, terms_agreed_at) "
            + "VALUES (?, 'hash', '김민수', NOW(6))",
        email);
    return jdbcTemplate.queryForObject("SELECT id FROM users WHERE email = ?", Long.class, email);
  }

  /** day일 뒤 hour시에 시작하는 무료(price 0) 슬롯. 시각은 DB 시각 기준이다. */
  private Long insertFreeSlot(int day, int hour, int capacity) {
    String startAt =
        "TIMESTAMP(CURDATE()) + INTERVAL %d DAY + INTERVAL %d HOUR".formatted(day, hour);
    jdbcTemplate.update(
        "INSERT INTO slot (space_id, start_at, end_at, price, capacity, remaining) "
            + "VALUES (?, %1$s, %1$s + INTERVAL 2 HOUR, 0, ?, ?)".formatted(startAt),
        spaceId,
        capacity,
        capacity);
    return jdbcTemplate.queryForObject("SELECT MAX(id) FROM slot", Long.class);
  }

  /**
   * 정원 1 무료 슬롯을 owner가 실제 서비스로 확정해 마감시키고(기한 NULL, 결제 없음), 같은 슬롯에 대기를 등록할 다른 사람을 만든다. 생성
   * 이력 1행은 서비스가 남긴다.
   */
  private CancelCase insertCancelCase() {
    Long ownerId = insertUser();
    Long waiterId = insertUser();
    Long slotId = insertFreeSlot(nextDay++, 10, 1);
    HoldResult result = reservationService.hold(ownerId, slotId);
    assertThat(result.created()).isTrue();
    assertThat(result.reservation().expiresAt()).isNull();
    assertThat(remaining(slotId)).isZero();
    return new CancelCase(ownerId, waiterId, slotId, result.reservation().reservationId());
  }

  private String reservationStatus(Long reservationId) {
    return jdbcTemplate.queryForObject(
        "SELECT status FROM reservation WHERE id = ?", String.class, reservationId);
  }

  private Long waitlistIdOf(Long userId, Long slotId) {
    return jdbcTemplate.queryForObject(
        "SELECT id FROM waitlist WHERE user_id = ? AND slot_id = ?", Long.class, userId, slotId);
  }

  /** 대상 1건이 toStatus가 된 이력 행의 id. 같은 slot 잠금 아래에서 차례로 들어가므로 id 순서가 커밋 순서다. */
  private long historyId(String targetType, Long targetId, String toStatus) {
    return jdbcTemplate.queryForObject(
        "SELECT id FROM status_history WHERE target_type = ? AND target_id = ? AND to_status = ?",
        Long.class,
        targetType,
        targetId,
        toStatus);
  }

  private int remaining(Long slotId) {
    return jdbcTemplate.queryForObject(
        "SELECT remaining FROM slot WHERE id = ?", Integer.class, slotId);
  }

  /** [remaining, pending_assignment] */
  private List<Integer> slotCounters(Long slotId) {
    return jdbcTemplate.queryForObject(
        "SELECT remaining, pending_assignment FROM slot WHERE id = ?",
        (rs, rowNum) -> List.of(rs.getInt(1), rs.getInt(2)),
        slotId);
  }

  private int count(String table) {
    return jdbcTemplate.queryForObject("SELECT COUNT(*) FROM " + table, Integer.class);
  }

  private record HoldRequest(Long userId, Long slotId) {}

  private record Outcomes(Map<String, Integer> counts, List<Long> reservationIds) {}

  private record CancelCase(Long ownerId, Long waiterId, Long slotId, Long reservationId) {}
}
