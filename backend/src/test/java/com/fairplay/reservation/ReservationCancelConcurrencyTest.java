package com.fairplay.reservation;

import static org.assertj.core.api.Assertions.assertThat;

import com.fairplay.TestcontainersConfiguration;
import com.fairplay.global.error.BusinessException;
import com.fairplay.reservation.dto.CancelReservationResponse;
import com.fairplay.reservation.dto.HandOver;
import com.fairplay.reservation.dto.HoldResult;
import com.fairplay.waitlist.WaitlistService;
import java.util.ArrayList;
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
 * 확정 예약 취소 동시성 테스트 (docs/api-spec.md 5번, adr/63-lock-slot-before-waitlist.md,
 * adr/64-waitlist-cancel-lock-order.md).
 *
 * <p>취소는 users → slot → 예약·결제·대기 행 순서로 잠근다. 승계 배정은 아직 없으므로(#70) #70이 따라야 할 같은 순서를 흉내 낸 배정과
 * 겨룬다. 순서는 sleep이 아니라 잠금 대기(performance_schema)와 latch로 고정하고, 고정하지 않은 경합은 여러 번 반복한다. 컨텍스트
 * (MySQL·Kafka 컨테이너)를 함께 쓰도록 설정을 다른 동시성 테스트와 똑같이 둔다. 테스트 설정은 스케줄링과 Kafka 리스너를 끄므로 outbox
 * 행은 PENDING으로 남는다.
 */
@SpringBootTest(properties = "spring.datasource.hikari.maximum-pool-size=30")
@Import(TestcontainersConfiguration.class)
class ReservationCancelConcurrencyTest {

  private static final Logger log = LoggerFactory.getLogger(ReservationCancelConcurrencyTest.class);
  private static final long TIMEOUT_SECONDS = 30;
  private static final long POLL_MILLIS = 100;
  private static final String CANCELLED = "CANCELLED";
  private static final String HELD = "HELD";
  private static final String REGISTERED = "REGISTERED";
  private static final String INVALID_STATE = "INVALID_STATE";
  private static final String DAILY_LIMIT_EXCEEDED = "DAILY_LIMIT_EXCEEDED";
  private static final String X_ROW = "X,REC_NOT_GAP";
  private static final int PRICE = 6000;
  private static final int RACE_ROUNDS = 30;
  private static final int MANY = 10;
  private static final int MANY_RACE_ROUNDS = 10;

  @Autowired ReservationService reservationService;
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
    executor = Executors.newFixedThreadPool(MANY + 2);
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

  // ---------------------------------------------------------------------------------------------
  // A. 같은 예약을 동시에 2번 취소
  // ---------------------------------------------------------------------------------------------

  /** A-1. 첫 취소가 끝까지 실행된 뒤 커밋 전이다. 두 번째 취소는 첫 쿼리인 users 잠금에서 기다리고, 그 뒤 CANCELLED를 읽는다. */
  @Test
  @DisplayName("같은 예약의 첫 취소가 커밋 전이면 두 번째 취소는 users에서 기다렸다가 INVALID_STATE이고 자리·환불·이벤트는 1번만 생긴다")
  void secondCancelWaitsOnUsersAndIsRejected() throws Exception {
    Long userId = insertUser();
    Long slotId = insertSlot(1, 0, 0);
    Long reservationId = insertConfirmed(userId, slotId);
    Long paymentId = insertPayment(reservationId, "APPROVED");
    Map<String, Integer> counts = new ConcurrentHashMap<>();
    List<CancelReservationResponse> responses = new CopyOnWriteArrayList<>();
    CountDownLatch cancelledUncommitted = new CountDownLatch(1);
    CountDownLatch commitFirst = new CountDownLatch(1);

    Future<?> first =
        executor.submit(
            () -> {
              transactionTemplate.executeWithoutResult(
                  status -> {
                    cancel(userId, reservationId, counts, responses);
                    cancelledUncommitted.countDown();
                    awaitLatch(commitFirst);
                  });
              return null;
            });
    List<Map<String, Object>> secondBlockedOn = new ArrayList<>();
    try {
      assertThat(cancelledUncommitted.await(TIMEOUT_SECONDS, TimeUnit.SECONDS)).isTrue();
      log.info("A-1 locks held by uncommitted cancel={}", heldLocks());
      Future<?> second = executor.submit(() -> cancel(userId, reservationId, counts, responses));
      awaitLockWaits(1);
      secondBlockedOn.addAll(lockWaitDetails());
      assertThat(second.isDone()).as("첫 취소 커밋 전 두 번째 취소 종료").isFalse();
      commitFirst.countDown();
      first.get(TIMEOUT_SECONDS, TimeUnit.SECONDS);
      second.get(TIMEOUT_SECONDS, TimeUnit.SECONDS);
    } finally {
      commitFirst.countDown();
    }
    log.info("A-1 secondBlockedOn={}", secondBlockedOn);

    assertThat(waitsOf(secondBlockedOn)).as("두 번째 취소가 기다린 잠금").containsExactly("users:" + X_ROW);
    assertThat(counts).containsExactlyInAnyOrderEntriesOf(Map.of(CANCELLED, 1, INVALID_STATE, 1));
    assertThat(responses).hasSize(1);
    assertThat(responses.get(0).refundAmount()).isEqualTo(PRICE);
    assertCancelledOnce(slotId, reservationId, paymentId);
  }

  /** A-2. 순서를 고정하지 않고 두 취소를 한 번에 출발시켜 여러 번 반복한다. */
  @Test
  @DisplayName("같은 예약을 동시에 2번 취소하면 매번 1건만 성공하고 1건은 INVALID_STATE이며 자리 +1·환불·outbox·이력은 1번이다")
  void doubleCancelRaceSucceedsOnce() throws Exception {
    for (int round = 0; round < RACE_ROUNDS; round++) {
      Long userId = insertUser();
      Long slotId = insertSlot(1, 0, 0);
      Long reservationId = insertConfirmed(userId, slotId);
      Long paymentId = insertPayment(reservationId, "APPROVED");
      Map<String, Integer> counts = new ConcurrentHashMap<>();
      List<CancelReservationResponse> responses = new CopyOnWriteArrayList<>();

      List<Throwable> failures =
          runTogether(
              List.of(
                  () -> cancel(userId, reservationId, counts, responses),
                  () -> cancel(userId, reservationId, counts, responses)));

      assertThat(failures).as("round %d 업무 오류가 아닌 예외", round).containsOnlyNulls();
      assertThat(counts)
          .as("round %d", round)
          .containsExactlyInAnyOrderEntriesOf(Map.of(CANCELLED, 1, INVALID_STATE, 1));
      assertThat(responses).as("round %d 응답", round).hasSize(1);
      assertCancelledOnce(slotId, reservationId, paymentId);
    }
    log.info("A-2 double cancel race rounds={} all CANCELLED 1 / INVALID_STATE 1", RACE_ROUNDS);
  }

  // ---------------------------------------------------------------------------------------------
  // B. 같은 사용자의 취소와 다른 요청
  // ---------------------------------------------------------------------------------------------

  /**
   * B-1. 같은 날 확정 예약 1건을 취소하는 중(커밋 전)에 같은 사용자가 같은 날 다른 슬롯에 임시 예약을, 다른 날 마감 슬롯에 대기 등록을 한다. 둘 다
   * users에서 기다리고, 취소가 커밋된 뒤의 활성 예약으로 판정해 성공한다.
   */
  @Test
  @DisplayName("확정 예약 취소가 커밋 전이면 같은 사용자의 같은 날 다른 슬롯 임시 예약과 대기 등록은 users에서 기다렸다가 둘 다 성공한다")
  void holdAndRegisterWaitOnUsersForCancelAndSucceed() throws Exception {
    SameUserCase c = insertSameUserCase();
    Map<String, Integer> counts = new ConcurrentHashMap<>();
    List<CancelReservationResponse> responses = new CopyOnWriteArrayList<>();
    CountDownLatch cancelledUncommitted = new CountDownLatch(1);
    CountDownLatch commitCancel = new CountDownLatch(1);
    Future<?> cancelling =
        executor.submit(
            () -> {
              transactionTemplate.executeWithoutResult(
                  status -> {
                    cancel(c.userId(), c.reservationId(), counts, responses);
                    cancelledUncommitted.countDown();
                    awaitLatch(commitCancel);
                  });
              return null;
            });
    List<Map<String, Object>> blockedOn = new ArrayList<>();
    Throwable holdFailure;
    Throwable registerFailure;
    try {
      assertThat(cancelledUncommitted.await(TIMEOUT_SECONDS, TimeUnit.SECONDS)).isTrue();
      Future<?> holding = executor.submit(() -> hold(c.userId(), c.sameDaySlotId(), counts));
      Future<?> registering = executor.submit(() -> register(c.userId(), c.fullSlotId(), counts));
      awaitLockWaits(2);
      blockedOn.addAll(lockWaitDetails());
      assertThat(holding.isDone() || registering.isDone()).as("취소 커밋 전 종료").isFalse();
      commitCancel.countDown();
      cancelling.get(TIMEOUT_SECONDS, TimeUnit.SECONDS);
      holdFailure = failureOf(holding);
      registerFailure = failureOf(registering);
    } finally {
      commitCancel.countDown();
    }
    log.info("B-1 blockedOn={}", blockedOn);

    assertThat(holdFailure).as("임시 예약 쪽 예외").isNull();
    assertThat(registerFailure).as("대기 등록 쪽 예외").isNull();
    assertThat(waitsOf(blockedOn))
        .as("임시 예약과 대기 등록이 기다린 잠금")
        .containsExactly("users:" + X_ROW, "users:" + X_ROW);
    assertThat(counts)
        .containsExactlyInAnyOrderEntriesOf(Map.of(CANCELLED, 1, HELD, 1, REGISTERED, 1));
    assertThat(reservationStatus(c.reservationId())).isEqualTo(CANCELLED);
    assertThat(slotCounters(c.cancelSlotId())).containsExactly(0, 1);
    assertThat(slotCounters(c.sameDaySlotId())).containsExactly(0, 0);
    assertThat(activeWaitlists(c.userId())).isEqualTo(1);
  }

  /** B-2. 순서를 고정하지 않고 취소·같은 날 임시 예약·대기 등록을 한 번에 출발시켜 여러 번 반복한다. */
  @Test
  @DisplayName(
      "같은 사용자의 취소·같은 날 다른 슬롯 임시 예약·대기 등록이 동시에 오면 교착 없이 임시 예약은 순서에 따라 성공하거나 DAILY_LIMIT_EXCEEDED다")
  void sameUserCancelHoldRegisterRaceNeverDeadlocks() throws Exception {
    Map<String, Integer> holdOutcomes = new ConcurrentHashMap<>();
    for (int round = 0; round < RACE_ROUNDS; round++) {
      SameUserCase c = insertSameUserCase();
      Map<String, Integer> counts = new ConcurrentHashMap<>();
      List<CancelReservationResponse> responses = new CopyOnWriteArrayList<>();

      List<Throwable> failures =
          runTogether(
              List.of(
                  () -> cancel(c.userId(), c.reservationId(), counts, responses),
                  () -> hold(c.userId(), c.sameDaySlotId(), counts),
                  () -> register(c.userId(), c.fullSlotId(), counts)));

      assertThat(failures).as("round %d 업무 오류가 아닌 예외(교착 등)", round).containsOnlyNulls();
      assertThat(counts.get(CANCELLED)).as("round %d 취소", round).isEqualTo(1);
      assertThat(counts.get(REGISTERED)).as("round %d 대기 등록", round).isEqualTo(1);
      String holdOutcome =
          counts.keySet().stream()
              .filter(key -> key.equals(HELD) || key.equals(DAILY_LIMIT_EXCEEDED))
              .findFirst()
              .orElseThrow();
      assertThat(counts).as("round %d 결과 종류", round).hasSize(3);
      assertThat(slotCounters(c.cancelSlotId())).as("round %d 취소 슬롯", round).containsExactly(0, 1);
      assertThat(slotCounters(c.sameDaySlotId()))
          .as("round %d 같은 날 슬롯", round)
          .containsExactly(holdOutcome.equals(HELD) ? 0 : 1, 0);
      holdOutcomes.merge(holdOutcome, 1, Integer::sum);
    }
    log.info("B-2 same user race rounds={} holdOutcomes={}", RACE_ROUNDS, holdOutcomes);
    assertThat(holdOutcomes.values().stream().mapToInt(Integer::intValue).sum())
        .isEqualTo(RACE_ROUNDS);
  }

  /**
   * B-3. 같은 사용자가 확정 예약을 취소하면서 같은 슬롯에 대기 등록을 한다. 취소를 중간에 세우려고 테스트가 예약 행을 먼저 잠가 둔다.
   *
   * <p>취소가 users·slot을 쥔 채 조건부 UPDATE에서 기다리는 사이 등록이 오면 등록은 users에서 기다린다. 취소에서 users 잠금이 빠지면
   * 취소는 slot만 쥐고, 등록은 users를 쥔 채 slot을 기다리며, 취소의 예약 UPDATE가 users에 S 잠금을 잡으려 해 교착이 생긴다
   * (adr/64-waitlist-cancel-lock-order.md, .work/58/log.md 실측).
   */
  @Test
  @DisplayName("같은 사용자가 확정 예약 취소 중 같은 슬롯에 대기 등록하면 교착 없이 등록은 users에서 기다렸다가 성공한다")
  void registerSameSlotWaitsOnUsersForCancel() throws Exception {
    Long userId = insertUser();
    Long slotId = insertSlot(1, 0, 0);
    Long reservationId = insertConfirmed(userId, slotId);
    insertPayment(reservationId, "APPROVED");
    Map<String, Integer> counts = new ConcurrentHashMap<>();
    List<CancelReservationResponse> responses = new CopyOnWriteArrayList<>();
    CountDownLatch startCancel = new CountDownLatch(1);
    CountDownLatch startRegister = new CountDownLatch(1);
    Future<?> cancelling =
        executor.submit(
            () -> {
              awaitLatch(startCancel);
              cancel(userId, reservationId, counts, responses);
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
                "SELECT id FROM reservation WHERE id = ? FOR UPDATE", Long.class, reservationId);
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
        "B-3 cancelBlockedOn={} bothBlockedOn={} cancelFailure={} registerFailure={} counts={}",
        cancelBlockedOn,
        bothBlockedOn,
        cancelFailure,
        registerFailure,
        counts);

    assertThat(tablesOf(cancelBlockedOn))
        .as("취소가 기다린 잠금 (테스트가 잡은 예약 행)")
        .containsOnly("reservation");
    assertThat(tablesOf(bothBlockedOn))
        .as("취소(예약 행)와 등록(users)이 기다린 잠금")
        .containsExactlyInAnyOrder("reservation", "users");
    assertThat(cancelFailure).as("취소 쪽 예외").isNull();
    assertThat(registerFailure).as("등록 쪽 예외").isNull();
    assertThat(counts).containsExactlyInAnyOrderEntriesOf(Map.of(CANCELLED, 1, REGISTERED, 1));
    assertThat(responses.get(0).handOver()).isEqualTo(HandOver.OPEN);
    assertThat(reservationStatus(reservationId)).isEqualTo(CANCELLED);
    assertThat(activeWaitlists(userId)).isEqualTo(1);
    assertThat(slotCounters(slotId)).containsExactly(0, 1);
  }

  // ---------------------------------------------------------------------------------------------
  // C. 같은 슬롯에서 취소와 다른 사람의 대기 등록
  // ---------------------------------------------------------------------------------------------

  /**
   * C-1. 다른 사람의 대기 등록이 끝까지 실행된 뒤 커밋 전이다. 취소는 다른 사용자라 users에서는 기다리지 않고 slot에서 기다린다. 취소의 예약
   * 일반 읽기가 이미 스냅샷을 만들었으므로, handOver는 잠금 읽기(FOR SHARE)여야 커밋된 등록을 보고 WAITLIST가 된다.
   */
  @Test
  @DisplayName("같은 슬롯의 다른 사람 대기 등록이 커밋 전이면 취소는 slot에서 기다렸다가 성공하고 handOver는 WAITLIST다")
  void cancelWaitsOnSlotForRegisterAndHandsOverToWaitlist() throws Exception {
    Long ownerId = insertUser();
    Long waiterId = insertUser();
    Long slotId = insertSlot(1, 0, 0);
    Long reservationId = insertConfirmed(ownerId, slotId);
    insertPayment(reservationId, "APPROVED");
    Map<String, Integer> counts = new ConcurrentHashMap<>();
    List<CancelReservationResponse> responses = new CopyOnWriteArrayList<>();
    CountDownLatch registeredUncommitted = new CountDownLatch(1);
    CountDownLatch commitRegister = new CountDownLatch(1);
    Future<?> registering =
        executor.submit(
            () -> {
              transactionTemplate.executeWithoutResult(
                  status -> {
                    register(waiterId, slotId, counts);
                    registeredUncommitted.countDown();
                    awaitLatch(commitRegister);
                  });
              return null;
            });
    List<Map<String, Object>> cancelBlockedOn = new ArrayList<>();
    try {
      assertThat(registeredUncommitted.await(TIMEOUT_SECONDS, TimeUnit.SECONDS)).isTrue();
      Future<?> cancelling =
          executor.submit(() -> cancel(ownerId, reservationId, counts, responses));
      awaitLockWaits(1);
      cancelBlockedOn.addAll(lockWaitDetails());
      assertThat(cancelling.isDone()).as("등록 커밋 전 취소 종료").isFalse();
      commitRegister.countDown();
      registering.get(TIMEOUT_SECONDS, TimeUnit.SECONDS);
      cancelling.get(TIMEOUT_SECONDS, TimeUnit.SECONDS);
    } finally {
      commitRegister.countDown();
    }
    log.info("C-1 cancelBlockedOn={} responses={}", cancelBlockedOn, responses);

    assertThat(waitsOf(cancelBlockedOn)).as("취소가 기다린 잠금").containsExactly("slot:" + X_ROW);
    assertThat(counts).containsExactlyInAnyOrderEntriesOf(Map.of(REGISTERED, 1, CANCELLED, 1));
    assertThat(responses).hasSize(1);
    assertThat(responses.get(0).handOver()).as("등록이 먼저 커밋됨").isEqualTo(HandOver.WAITLIST);
    assertThat(activeWaitlists(waiterId)).isEqualTo(1);
    assertThat(slotCounters(slotId)).containsExactly(0, 1);
  }

  /** C-2. 취소가 끝까지 실행된 뒤 커밋 전이다. 다른 사람의 대기 등록은 slot에서 기다렸다가 성공하고, 취소 시점에는 대기가 없어 OPEN이다. */
  @Test
  @DisplayName("같은 슬롯의 취소가 커밋 전이면 다른 사람 대기 등록은 slot에서 기다렸다가 성공하고 취소의 handOver는 OPEN이다")
  void registerWaitsOnSlotForCancel() throws Exception {
    Long ownerId = insertUser();
    Long waiterId = insertUser();
    Long slotId = insertSlot(1, 0, 0);
    Long reservationId = insertConfirmed(ownerId, slotId);
    insertPayment(reservationId, "APPROVED");
    Map<String, Integer> counts = new ConcurrentHashMap<>();
    List<CancelReservationResponse> responses = new CopyOnWriteArrayList<>();
    CountDownLatch cancelledUncommitted = new CountDownLatch(1);
    CountDownLatch commitCancel = new CountDownLatch(1);
    Future<?> cancelling =
        executor.submit(
            () -> {
              transactionTemplate.executeWithoutResult(
                  status -> {
                    cancel(ownerId, reservationId, counts, responses);
                    cancelledUncommitted.countDown();
                    awaitLatch(commitCancel);
                  });
              return null;
            });
    List<Map<String, Object>> registerBlockedOn = new ArrayList<>();
    try {
      assertThat(cancelledUncommitted.await(TIMEOUT_SECONDS, TimeUnit.SECONDS)).isTrue();
      log.info("C-2 locks held by uncommitted cancel={}", heldLocks());
      Future<?> registering = executor.submit(() -> register(waiterId, slotId, counts));
      awaitLockWaits(1);
      registerBlockedOn.addAll(lockWaitDetails());
      assertThat(registering.isDone()).as("취소 커밋 전 등록 종료").isFalse();
      commitCancel.countDown();
      cancelling.get(TIMEOUT_SECONDS, TimeUnit.SECONDS);
      registering.get(TIMEOUT_SECONDS, TimeUnit.SECONDS);
    } finally {
      commitCancel.countDown();
    }
    log.info("C-2 registerBlockedOn={}", registerBlockedOn);

    assertThat(waitsOf(registerBlockedOn)).as("등록이 기다린 잠금").containsExactly("slot:" + X_ROW);
    assertThat(counts).containsExactlyInAnyOrderEntriesOf(Map.of(CANCELLED, 1, REGISTERED, 1));
    assertThat(responses.get(0).handOver()).isEqualTo(HandOver.OPEN);
    assertThat(activeWaitlists(waiterId)).isEqualTo(1);
    assertThat(slotCounters(slotId)).containsExactly(0, 1);
  }

  /**
   * C-3. 순서를 고정하지 않고 취소와 다른 사람의 대기 등록을 한 번에 출발시켜 여러 번 반복한다. 두 요청은 slot 잠금으로 차례가 정해지므로, 상태
   * 이력 id 순서로 먼저 커밋된 쪽을 알 수 있다. 등록이 먼저면 WAITLIST, 취소가 먼저면 OPEN이어야 한다.
   */
  @Test
  @DisplayName("같은 슬롯의 취소와 다른 사람 대기 등록이 동시에 오면 교착 없이 둘 다 성공하고 등록이 먼저 끝났을 때만 handOver는 WAITLIST다")
  void cancelAndOtherRegisterRaceMatchesHandOver() throws Exception {
    Map<String, Integer> outcomes = new ConcurrentHashMap<>();
    for (int round = 0; round < RACE_ROUNDS; round++) {
      Long ownerId = insertUser();
      Long waiterId = insertUser();
      Long slotId = insertSlot(1, 0, 0);
      Long reservationId = insertConfirmed(ownerId, slotId);
      insertPayment(reservationId, "APPROVED");
      Map<String, Integer> counts = new ConcurrentHashMap<>();
      List<CancelReservationResponse> responses = new CopyOnWriteArrayList<>();

      List<Throwable> failures =
          runTogether(
              List.of(
                  () -> cancel(ownerId, reservationId, counts, responses),
                  () -> register(waiterId, slotId, counts)));

      assertThat(failures).as("round %d 업무 오류가 아닌 예외(교착 등)", round).containsOnlyNulls();
      assertThat(counts)
          .as("round %d", round)
          .containsExactlyInAnyOrderEntriesOf(Map.of(CANCELLED, 1, REGISTERED, 1));
      boolean registerFirst =
          historyId("WAITLIST", waitlistIdOf(waiterId, slotId), "WAITING")
              < historyId("RESERVATION", reservationId, CANCELLED);
      assertThat(responses.get(0).handOver())
          .as("round %d 등록이 먼저=%s", round, registerFirst)
          .isEqualTo(registerFirst ? HandOver.WAITLIST : HandOver.OPEN);
      assertThat(slotCounters(slotId)).as("round %d 자리 수", round).containsExactly(0, 1);
      outcomes.merge(
          registerFirst ? "register-first/WAITLIST" : "cancel-first/OPEN", 1, Integer::sum);
    }
    log.info("C-3 cancel/other register race rounds={} outcomes={}", RACE_ROUNDS, outcomes);
    assertThat(outcomes.values().stream().mapToInt(Integer::intValue).sum()).isEqualTo(RACE_ROUNDS);
  }

  // ---------------------------------------------------------------------------------------------
  // D. 흉내 낸 승계 배정(#70)과 같은 슬롯 취소
  // ---------------------------------------------------------------------------------------------

  /**
   * D-1. 앞선 취소로 승계 대기 자리 1개가 있는 정원 2 슬롯. 배정이 1순위의 users·slot을 잡고 끝까지 실행된 뒤 커밋 전에 남은 확정 예약의 취소가
   * 온다. 취소는 slot에서 기다렸다가 성공하고, 2순위가 아직 WAITING이라 handOver는 WAITLIST다.
   */
  @Test
  @DisplayName("배정이 커밋 전이면 같은 슬롯 취소는 slot에서 기다렸다가 성공하고 pending_assignment는 1, 1순위만 OFFERED다")
  void cancelWaitsOnSlotForAssignment() throws Exception {
    AssignCase c = insertAssignCase();
    Map<String, Integer> counts = new ConcurrentHashMap<>();
    List<CancelReservationResponse> responses = new CopyOnWriteArrayList<>();
    CountDownLatch start = new CountDownLatch(1);
    Future<?> cancelling =
        executor.submit(
            () -> {
              awaitLatch(start);
              cancel(c.ownerId(), c.reservationId(), counts, responses);
              return null;
            });

    List<Map<String, Object>> cancelBlockedOn = new ArrayList<>();
    Assignment assignment;
    try {
      assignment =
          transactionTemplate.execute(
              status -> {
                Assignment result = assign(c.slotId());
                start.countDown();
                awaitLockWaits(1);
                cancelBlockedOn.addAll(lockWaitDetails());
                return result;
              });
    } finally {
      start.countDown();
    }
    Throwable cancelFailure = failureOf(cancelling);
    log.info("D-1 cancelBlockedOn={} assignment={}", cancelBlockedOn, assignment);

    assertThat(cancelFailure).as("취소 쪽 예외").isNull();
    assertThat(waitsOf(cancelBlockedOn)).as("취소가 기다린 잠금").containsExactly("slot:" + X_ROW);
    assertThat(assignment).isEqualTo(new Assignment(c.first(), c.first(), 1));
    assertThat(counts).containsExactlyInAnyOrderEntriesOf(Map.of(CANCELLED, 1));
    assertThat(responses.get(0).handOver()).isEqualTo(HandOver.WAITLIST);
    assertAssignedFirstAndCancelled(c);
  }

  /** D-2. 취소가 끝까지 실행된 뒤 커밋 전이다. 배정은 1순위의 users를 잡고 slot에서 기다렸다가 1순위를 그대로 배정한다. */
  @Test
  @DisplayName("같은 슬롯 취소가 커밋 전이면 배정은 slot에서 기다렸다가 1순위를 OFFERED로 고르고 pending_assignment는 1이다")
  void assignmentWaitsOnSlotForCancel() throws Exception {
    AssignCase c = insertAssignCase();
    Map<String, Integer> counts = new ConcurrentHashMap<>();
    List<CancelReservationResponse> responses = new CopyOnWriteArrayList<>();
    CountDownLatch cancelledUncommitted = new CountDownLatch(1);
    CountDownLatch commitCancel = new CountDownLatch(1);
    CountDownLatch startAssignment = new CountDownLatch(1);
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
    Future<List<Assignment>> assigning =
        executor.submit(
            () -> {
              awaitLatch(startAssignment);
              return assignWithOneRetry(c.slotId());
            });
    List<Map<String, Object>> assignmentBlockedOn = new ArrayList<>();
    List<Assignment> attempts;
    try {
      assertThat(cancelledUncommitted.await(TIMEOUT_SECONDS, TimeUnit.SECONDS)).isTrue();
      log.info("D-2 locks held by uncommitted cancel={}", heldLocks());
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
    log.info("D-2 assignmentBlockedOn={} attempts={}", assignmentBlockedOn, attempts);

    assertThat(waitsOf(assignmentBlockedOn)).as("배정이 기다린 잠금").containsExactly("slot:" + X_ROW);
    assertThat(attempts).containsExactly(new Assignment(c.first(), c.first(), 1));
    assertThat(counts).containsExactlyInAnyOrderEntriesOf(Map.of(CANCELLED, 1));
    assertThat(responses.get(0).handOver()).isEqualTo(HandOver.WAITLIST);
    assertAssignedFirstAndCancelled(c);
  }

  /** D-3. 순서를 고정하지 않고 취소와 배정을 한 번에 출발시켜 여러 번 반복한다. 어느 쪽이 먼저 끝났는지는 상태 이력 id 순서로 남긴다. */
  @Test
  @DisplayName("같은 슬롯의 취소와 배정이 동시에 오면 교착 없이 둘 다 끝나고 pending_assignment는 1, 1순위만 OFFERED다")
  void cancelAndAssignmentRaceNeverDeadlocks() throws Exception {
    Map<String, Integer> firstFinished = new ConcurrentHashMap<>();
    for (int round = 0; round < RACE_ROUNDS; round++) {
      AssignCase c = insertAssignCase();
      Map<String, Integer> counts = new ConcurrentHashMap<>();
      List<CancelReservationResponse> responses = new CopyOnWriteArrayList<>();
      List<List<Assignment>> attemptsHolder = new CopyOnWriteArrayList<>();

      List<Throwable> failures =
          runTogether(
              List.of(
                  () -> cancel(c.ownerId(), c.reservationId(), counts, responses),
                  () -> attemptsHolder.add(assignWithOneRetry(c.slotId()))));

      assertThat(failures).as("round %d 업무 오류가 아닌 예외(교착 등)", round).containsOnlyNulls();
      assertThat(counts)
          .as("round %d", round)
          .containsExactlyInAnyOrderEntriesOf(Map.of(CANCELLED, 1));
      assertThat(attemptsHolder.get(0))
          .as("round %d 배정", round)
          .containsExactly(new Assignment(c.first(), c.first(), 1));
      assertThat(responses.get(0).handOver()).as("round %d", round).isEqualTo(HandOver.WAITLIST);
      assertAssignedFirstAndCancelled(c);
      boolean cancelFirst =
          historyId("RESERVATION", c.reservationId(), CANCELLED)
              < historyId("WAITLIST", c.first(), "OFFERED");
      firstFinished.merge(cancelFirst ? "cancel" : "assignment", 1, Integer::sum);
    }
    log.info("D-3 cancel/assignment race rounds={} firstFinished={}", RACE_ROUNDS, firstFinished);
    assertThat(firstFinished.values().stream().mapToInt(Integer::intValue).sum())
        .isEqualTo(RACE_ROUNDS);
  }

  // ---------------------------------------------------------------------------------------------
  // E. 같은 슬롯에서 서로 다른 N명이 동시에 취소
  // ---------------------------------------------------------------------------------------------

  /** E-1. 테스트가 slot을 먼저 잠가 N명의 취소가 모두 slot에서 기다리게 한 뒤 놓는다. */
  @Test
  @DisplayName(
      "정원 10 슬롯의 서로 다른 10명이 동시에 취소하면 모두 slot에서 기다렸다가 10건 성공하고 pending_assignment +10, outbox 10건이다")
  void manyUsersCancelSameSlotAfterWaitingOnSlot() throws Exception {
    ManyCase c = insertManyCase();
    Map<String, Integer> counts = new ConcurrentHashMap<>();
    List<CancelReservationResponse> responses = new CopyOnWriteArrayList<>();
    CountDownLatch ready = new CountDownLatch(MANY);
    CountDownLatch start = new CountDownLatch(1);
    List<Future<?>> futures = new ArrayList<>();
    List<Map<String, Object>> blockedOn = new ArrayList<>();
    try {
      for (int i = 0; i < MANY; i++) {
        Long userId = c.userIds().get(i);
        Long reservationId = c.reservationIds().get(i);
        futures.add(
            executor.submit(
                startTogether(
                    ready, start, () -> cancel(userId, reservationId, counts, responses))));
      }
      assertThat(ready.await(TIMEOUT_SECONDS, TimeUnit.SECONDS)).isTrue();
      transactionTemplate.executeWithoutResult(
          status -> {
            jdbcTemplate.queryForObject(
                "SELECT id FROM slot WHERE id = ? FOR UPDATE", Long.class, c.slotId());
            start.countDown();
            awaitLockWaits(MANY);
            blockedOn.addAll(lockWaitDetails());
          });
      for (Future<?> future : futures) {
        future.get(TIMEOUT_SECONDS, TimeUnit.SECONDS);
      }
    } finally {
      start.countDown();
    }
    log.info("E-1 blockedOn={}", blockedOn);

    assertThat(waitsOf(blockedOn)).as("취소들이 기다린 잠금").hasSize(MANY).containsOnly("slot:" + X_ROW);
    assertThat(counts).containsExactlyInAnyOrderEntriesOf(Map.of(CANCELLED, MANY));
    assertManyCancelled(c, responses);
  }

  /** E-2. 순서를 고정하지 않고 N명의 취소를 한 번에 출발시켜 여러 번 반복한다. */
  @Test
  @DisplayName("같은 슬롯의 서로 다른 10명이 동시에 취소하면 매번 교착 없이 10건 성공하고 자리·환불·outbox·이력이 10건씩이다")
  void manyUsersCancelRace() throws Exception {
    for (int round = 0; round < MANY_RACE_ROUNDS; round++) {
      ManyCase c = insertManyCase();
      Map<String, Integer> counts = new ConcurrentHashMap<>();
      List<CancelReservationResponse> responses = new CopyOnWriteArrayList<>();
      List<Runnable> works = new ArrayList<>();
      for (int i = 0; i < MANY; i++) {
        Long userId = c.userIds().get(i);
        Long reservationId = c.reservationIds().get(i);
        works.add(() -> cancel(userId, reservationId, counts, responses));
      }

      List<Throwable> failures = runTogether(works);

      assertThat(failures).as("round %d 업무 오류가 아닌 예외(교착 등)", round).containsOnlyNulls();
      assertThat(counts)
          .as("round %d", round)
          .containsExactlyInAnyOrderEntriesOf(Map.of(CANCELLED, MANY));
      assertManyCancelled(c, responses);
    }
    log.info("E-2 many cancel race rounds={} users={} all CANCELLED", MANY_RACE_ROUNDS, MANY);
  }

  // ---------------------------------------------------------------------------------------------
  // 흉내 낸 배정 (#70)
  // ---------------------------------------------------------------------------------------------

  /**
   * #70 승계 배정이 따라야 할 잠금 순서를 흉내 낸 것이다. 실제 #70 코드가 아니다 (#70이 아직 없음). 모양은
   * WaitlistCancelConcurrencyTest의 흉내와 같다.
   *
   * <p>ADR 63·64와 .work/58/plan.md "#70에 넘길 계약"의 순서를 지킨다. 잠그지 않고 1순위 후보를 읽은 뒤 그 후보의 users, slot을 차례로
   * 잠그고, 1순위를 잠금 조회로 다시 골라 후보와 같은지 본다. 다르면 아무것도 바꾸지 않고 그 결과를 돌려준다. 같으면 조건부 UPDATE로
   * OFFERED로 바꾸고 승계 HELD를 만들고 pending_assignment를 줄이고(조건 > 0) 이력을 남긴다. 같은 날 한도(SKIPPED_LIMIT), 대기자가
   * 없을 때의 remaining + 1, inbox, 알림, outbox는 흉내 내지 않는다. 다시 시도는 {@link #assignWithOneRetry}가 새 트랜잭션으로 한 번만
   * 한다.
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
        .as("흉내 배정의 pending_assignment - 1")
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

  // ---------------------------------------------------------------------------------------------
  // 요청과 결과 집계
  // ---------------------------------------------------------------------------------------------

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

  private void hold(Long userId, Long slotId, Map<String, Integer> counts) {
    try {
      HoldResult result = reservationService.hold(userId, slotId);
      counts.merge(result.created() ? HELD : "HELD_EXISTING", 1, Integer::sum);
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
  // 잠금 관찰 (performance_schema)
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

  /**
   * 기다리는 잠금마다 1행: 테이블·인덱스·잠금 종류. data_lock_waits는 (기다리는 잠금, 막는 잠금) 쌍마다 1행이라, 같은 행을 여럿이 기다리면
   * 앞서 기다리는 요청도 막는 쪽으로 잡혀 행이 늘어난다. 그래서 기다리는 잠금 id로 한 번만 센다.
   */
  private List<Map<String, Object>> lockWaitDetails() {
    return rootJdbcTemplate.queryForList(
        "SELECT l.OBJECT_NAME, l.INDEX_NAME, l.LOCK_TYPE, l.LOCK_MODE, l.LOCK_DATA "
            + "FROM performance_schema.data_locks l "
            + "WHERE l.ENGINE_LOCK_ID IN "
            + "(SELECT w.REQUESTING_ENGINE_LOCK_ID FROM performance_schema.data_lock_waits w)");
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

  /** "테이블:잠금 종류" */
  private static List<String> waitsOf(List<Map<String, Object>> lockWaits) {
    return lockWaits.stream()
        .map(row -> row.get("OBJECT_NAME") + ":" + row.get("LOCK_MODE"))
        .toList();
  }

  // ---------------------------------------------------------------------------------------------
  // 결과 확인
  // ---------------------------------------------------------------------------------------------

  /** 정원 1 슬롯의 확정 예약 1건이 정확히 1번 취소됐다. */
  private void assertCancelledOnce(Long slotId, Long reservationId, Long paymentId) {
    assertThat(reservationStatus(reservationId)).isEqualTo(CANCELLED);
    assertThat(paymentStatus(paymentId)).isEqualTo("REFUNDED");
    assertThat(slotCounters(slotId)).as("[remaining, pending_assignment]").containsExactly(0, 1);
    assertThat(outboxEventIds(slotId)).as("outbox").hasSize(1);
    assertThat(histories("RESERVATION", reservationId)).containsExactly("CONFIRMED->CANCELLED");
    assertThat(histories("PAYMENT", paymentId)).containsExactly("APPROVED->REFUNDED");
  }

  /** D: 1순위만 OFFERED(승계 HELD 1건), 2순위 WAITING, 남은 확정 예약 CANCELLED, pending_assignment 1 + 1 - 1 = 1. */
  private void assertAssignedFirstAndCancelled(AssignCase c) {
    assertThat(waitlistStatus(c.first())).isEqualTo("OFFERED");
    assertThat(waitlistStatus(c.second())).isEqualTo("WAITING");
    assertThat(successionHeldWaitlistIds(c.slotId())).containsExactly(c.first());
    assertThat(reservationStatus(c.reservationId())).isEqualTo(CANCELLED);
    assertThat(paymentStatus(c.paymentId())).isEqualTo("REFUNDED");
    List<Integer> counters = slotCounters(c.slotId());
    assertThat(counters).as("[remaining, pending_assignment]").containsExactly(0, 1);
    assertThat(counters.get(1)).as("pending_assignment ≥ 0").isGreaterThanOrEqualTo(0);
    assertThat(outboxEventIds(c.slotId())).hasSize(1);
  }

  /** E: N건 모두 취소, pending_assignment N, 환불 N, outbox N(event_id 서로 다름), 예약 이력의 event_id가 outbox와 1:1. */
  private void assertManyCancelled(ManyCase c, List<CancelReservationResponse> responses) {
    assertThat(responses).hasSize(MANY);
    assertThat(responses).allSatisfy(r -> assertThat(r.refundAmount()).isEqualTo(PRICE));
    assertThat(slotCounters(c.slotId())).containsExactly(0, MANY);
    assertThat(
            jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM reservation WHERE slot_id = ? AND status = 'CANCELLED'",
                Integer.class,
                c.slotId()))
        .isEqualTo(MANY);
    assertThat(
            jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM payment p JOIN reservation r ON r.id = p.reservation_id "
                    + "WHERE r.slot_id = ? AND p.status = 'REFUNDED'",
                Integer.class,
                c.slotId()))
        .isEqualTo(MANY);
    List<String> eventIds = outboxEventIds(c.slotId());
    assertThat(eventIds).hasSize(MANY);
    assertThat(new HashSet<>(eventIds)).hasSize(MANY);
    List<String> historyEventIds =
        jdbcTemplate.queryForList(
            "SELECT h.event_id FROM status_history h JOIN reservation r ON r.id = h.target_id "
                + "WHERE h.target_type = 'RESERVATION' AND h.to_status = 'CANCELLED' AND r.slot_id = ?",
            String.class,
            c.slotId());
    assertThat(historyEventIds).containsExactlyInAnyOrderElementsOf(eventIds);
    assertThat(
            jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM status_history h JOIN payment p ON p.id = h.target_id "
                    + "JOIN reservation r ON r.id = p.reservation_id "
                    + "WHERE h.target_type = 'PAYMENT' AND r.slot_id = ?",
                Integer.class,
                c.slotId()))
        .isEqualTo(MANY);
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
    String email = "rcancel-" + UUID.randomUUID() + "@example.com";
    jdbcTemplate.update(
        "INSERT INTO users (email, password_hash, name, terms_agreed_at) "
            + "VALUES (?, 'hash', '김민수', NOW(6))",
        email);
    return jdbcTemplate.queryForObject("SELECT id FROM users WHERE email = ?", Long.class, email);
  }

  /** nextDay일 뒤 10시에 시작하는 슬롯. 날짜는 슬롯마다 하루씩 뒤로 가고, 시각은 DB 시각 기준이다. */
  private Long insertSlot(int capacity, int remaining, int pendingAssignment) {
    return insertSlotAt(nextDay++, 10, capacity, remaining, pendingAssignment);
  }

  private Long insertSlotAt(int day, int hour, int capacity, int remaining, int pendingAssignment) {
    String startAt =
        "TIMESTAMP(CURDATE()) + INTERVAL %d DAY + INTERVAL %d HOUR".formatted(day, hour);
    jdbcTemplate.update(
        "INSERT INTO slot (space_id, start_at, end_at, price, capacity, remaining, pending_assignment) "
            + "VALUES (?, %1$s, %1$s + INTERVAL 2 HOUR, ?, ?, ?, ?)".formatted(startAt),
        spaceId,
        PRICE,
        capacity,
        remaining,
        pendingAssignment);
    return jdbcTemplate.queryForObject("SELECT MAX(id) FROM slot", Long.class);
  }

  private Long insertConfirmed(Long userId, Long slotId) {
    String reservationNo = "FP-TEST-" + UUID.randomUUID().toString().substring(0, 8);
    jdbcTemplate.update(
        "INSERT INTO reservation (reservation_no, user_id, slot_id, type, expires_at, status, confirmed_at) "
            + "VALUES (?, ?, ?, 'NORMAL', NOW(6) + INTERVAL 10 MINUTE, 'CONFIRMED', NOW(6))",
        reservationNo,
        userId,
        slotId);
    return jdbcTemplate.queryForObject(
        "SELECT id FROM reservation WHERE reservation_no = ?", Long.class, reservationNo);
  }

  private Long insertPayment(Long reservationId, String status) {
    String key = UUID.randomUUID().toString();
    jdbcTemplate.update(
        "INSERT INTO payment (reservation_id, idempotency_key, scenario, amount, status) "
            + "VALUES (?, ?, 'APPROVE', ?, ?)",
        reservationId,
        key,
        PRICE,
        status);
    return jdbcTemplate.queryForObject(
        "SELECT id FROM payment WHERE idempotency_key = ?", Long.class, key);
  }

  private Long insertWaitlist(Long userId, Long slotId) {
    jdbcTemplate.update(
        "INSERT INTO waitlist (user_id, slot_id, status) VALUES (?, ?, 'WAITING')", userId, slotId);
    return jdbcTemplate.queryForObject("SELECT MAX(id) FROM waitlist", Long.class);
  }

  /** 다른 사람이 정원 1자리를 확정한 마감 슬롯. */
  private Long insertFullSlot() {
    Long slotId = insertSlot(1, 0, 0);
    insertConfirmed(insertUser(), slotId);
    return slotId;
  }

  /**
   * B: 사용자 1명. 그 사람이 D일 10시 슬롯에 확정 예약(승인 결제)을 갖고, D일 14시에 빈 슬롯(정원 1)이 있고, 다른 날 마감 슬롯이 있다.
   */
  private SameUserCase insertSameUserCase() {
    Long userId = insertUser();
    int day = nextDay++;
    Long cancelSlotId = insertSlotAt(day, 10, 1, 0, 0);
    Long reservationId = insertConfirmed(userId, cancelSlotId);
    insertPayment(reservationId, "APPROVED");
    Long sameDaySlotId = insertSlotAt(day, 14, 1, 1, 0);
    return new SameUserCase(userId, cancelSlotId, reservationId, sameDaySlotId, insertFullSlot());
  }

  /**
   * D: 정원 2 슬롯. 앞선 취소로 승계 대기 자리 1개(pending_assignment 1)가 있고, 남은 1자리는 owner의 확정 예약(승인 결제)이며, 대기는
   * 1순위·2순위 두 명이다.
   */
  private AssignCase insertAssignCase() {
    Long slotId = insertSlot(2, 0, 1);
    Long ownerId = insertUser();
    Long reservationId = insertConfirmed(ownerId, slotId);
    Long paymentId = insertPayment(reservationId, "APPROVED");
    Long first = insertWaitlist(insertUser(), slotId);
    Long second = insertWaitlist(insertUser(), slotId);
    return new AssignCase(slotId, ownerId, reservationId, paymentId, first, second);
  }

  /** E: 정원 MANY 마감 슬롯을 서로 다른 MANY명이 1자리씩 확정(승인 결제)했다. */
  private ManyCase insertManyCase() {
    Long slotId = insertSlot(MANY, 0, 0);
    List<Long> userIds = new ArrayList<>();
    List<Long> reservationIds = new ArrayList<>();
    for (int i = 0; i < MANY; i++) {
      Long userId = insertUser();
      Long reservationId = insertConfirmed(userId, slotId);
      insertPayment(reservationId, "APPROVED");
      userIds.add(userId);
      reservationIds.add(reservationId);
    }
    return new ManyCase(slotId, userIds, reservationIds);
  }

  private String reservationStatus(Long reservationId) {
    return jdbcTemplate.queryForObject(
        "SELECT status FROM reservation WHERE id = ?", String.class, reservationId);
  }

  private String paymentStatus(Long paymentId) {
    return jdbcTemplate.queryForObject(
        "SELECT status FROM payment WHERE id = ?", String.class, paymentId);
  }

  private String waitlistStatus(Long waitlistId) {
    return jdbcTemplate.queryForObject(
        "SELECT status FROM waitlist WHERE id = ?", String.class, waitlistId);
  }

  private Long waitlistIdOf(Long userId, Long slotId) {
    return jdbcTemplate.queryForObject(
        "SELECT id FROM waitlist WHERE user_id = ? AND slot_id = ?", Long.class, userId, slotId);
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

  private List<String> outboxEventIds(Long slotId) {
    return jdbcTemplate.queryForList(
        "SELECT event_id FROM outbox "
            + "WHERE slot_id = ? AND event_type = 'ReservationCancelled' AND status = 'PENDING'",
        String.class,
        slotId);
  }

  /** 대상 1건의 상태 이력 "from->to". 시드로 넣은 행은 생성 이력이 없다. */
  private List<String> histories(String targetType, Long targetId) {
    return jdbcTemplate.queryForList(
        "SELECT CONCAT(from_status, '->', to_status) FROM status_history "
            + "WHERE target_type = ? AND target_id = ? ORDER BY id",
        String.class,
        targetType,
        targetId);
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

  private record SameUserCase(
      Long userId, Long cancelSlotId, Long reservationId, Long sameDaySlotId, Long fullSlotId) {}

  private record AssignCase(
      Long slotId, Long ownerId, Long reservationId, Long paymentId, Long first, Long second) {}

  private record ManyCase(Long slotId, List<Long> userIds, List<Long> reservationIds) {}
}
