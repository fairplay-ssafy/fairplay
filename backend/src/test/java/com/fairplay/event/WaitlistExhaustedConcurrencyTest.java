package com.fairplay.event;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.fairplay.TestcontainersConfiguration;
import com.fairplay.event.payload.OfferExpiredPayload;
import com.fairplay.event.payload.ReservationCancelledPayload;
import com.fairplay.global.error.BusinessException;
import com.fairplay.reservation.ReservationExpiryService;
import com.fairplay.reservation.ReservationService;
import com.fairplay.waitlist.WaitlistService;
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
 * 대기자가 없으면 승계 대기 자리를 일반 예약으로 여는 처리(#72, docs/erd.md "대기자 없음")의 동시성 테스트.
 *
 * <p>개방은 실제 경로({@link InboxService#process} → 처리기 → {@code SuccessionService#onWaitlistExhausted})로
 * 돌린다. 확정 취소는 실제 {@link ReservationService#cancel}, 승계 만료는 실제 {@link ReservationExpiryService#expire}로
 * 만들어 outbox의 eventId를 쓴다.
 *
 * <ul>
 *   <li>순서는 sleep이 아니라 latch와 잠금 대기(performance_schema.data_lock_waits)로 고정한다. "커밋 전" 상태는 서비스 호출을
 *       바깥 트랜잭션으로 감싸(REQUIRED로 합류) 커밋을 latch로 미룬다.
 *   <li>교착은 각 스레드의 예외와 InnoDB 교착 카운터(INNODB_METRICS lock_deadlocks)로 확인한다.
 *   <li>끝날 때마다 docs/erd.md 정합성 검사 ①~④·⑥이 0행인지 본다.
 * </ul>
 *
 * <p>컨텍스트(MySQL·Kafka 컨테이너)를 함께 쓰도록 설정을 SuccessionConcurrencyTest와 똑같이 둔다.
 */
@SpringBootTest(properties = "spring.datasource.hikari.maximum-pool-size=30")
@Import(TestcontainersConfiguration.class)
class WaitlistExhaustedConcurrencyTest {

  private static final Logger log = LoggerFactory.getLogger(WaitlistExhaustedConcurrencyTest.class);
  private static final long TIMEOUT_SECONDS = 30;
  private static final Duration TIMEOUT = Duration.ofSeconds(TIMEOUT_SECONDS);
  private static final Duration POLL = Duration.ofMillis(50);
  private static final int RACE_ROUNDS = 10;
  private static final int HOLDERS = 5;
  private static final int DUPLICATES = 5;
  private static final String NOT_LOCKED_MESSAGE = "first waiting user was not locked";

  private static final String PROCESSED = "PROCESSED";
  private static final String HELD = "HELD";
  private static final String CANCELLED = "CANCELLED";
  private static final String REGISTERED = "REGISTERED";
  private static final String RETRY_NEEDED = "RETRY_NEEDED";
  private static final String SLOT_AVAILABLE = "SLOT_AVAILABLE";
  private static final String SLOT_FULL = "SLOT_FULL";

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
    executor = Executors.newFixedThreadPool(HOLDERS + 2);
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

  // --- 1. 대기 등록 vs 개방 (개방 경로) ---

  @Test
  @DisplayName(
      "취소 이벤트의 개방이 커밋 전이면 같은 슬롯 새 대기 등록은 slot에서 기다렸다가 SLOT_AVAILABLE로 거절되고 대기 행 없이 자리는 (1,0)이다")
  void cancelOpenFirstThenRegisterIsSlotAvailable() throws Exception {
    int day = nextDay++;
    CancelCase c = insertCancelCase(day, 1);
    // 1순위는 같은 날 다른 슬롯 확정 예약이 있어 SKIPPED_LIMIT가 되고, 대기자가 없어 자리가 열린다
    Long firstUserId = insertUser();
    insertReservation(firstUserId, insertSlot(day, 14, 1, 0), "CONFIRMED");
    Long first = insertWaitlist(firstUserId, c.slotId(), 10);
    Long newcomerId = insertUser();
    UUID eventId = cancel(c.userIds().get(0), c.reservationIds().get(0));

    Map<String, Integer> outcomes = new ConcurrentHashMap<>();
    Ordered ordered =
        uncommittedThen(
            () -> processCancelledRecording(eventId, c, 0, outcomes),
            () -> registerRecording(newcomerId, c.slotId(), outcomes));
    log.info("1a blockedOn={} outcomes={}", ordered.blockedOn(), outcomes);

    assertThat(ordered.failures()).as("예외(교착 등)").isEmpty();
    assertThat(tablesOf(ordered.blockedOn())).as("등록이 기다린 잠금").containsExactly("slot");
    assertThat(outcomes)
        .containsExactlyInAnyOrderEntriesOf(Map.of(PROCESSED, 1, SLOT_AVAILABLE, 1));
    assertThat(inboxCount(eventId)).isEqualTo(1);
    assertThat(waitlistStatus(first)).isEqualTo("SKIPPED_LIMIT");
    assertThat(waitlistCountOf(newcomerId, c.slotId())).as("새 등록자 대기 행").isZero();
    assertThat(successionHeldWaitlistIds(c.slotId())).isEmpty();
    assertThat(slotCounters(c.slotId())).containsExactly(1, 0);
    assertThat(openedEventIds(c.slotId())).containsExactly(eventId.toString());
    assertThat(notifications()).isEmpty();
  }

  @Test
  @DisplayName(
      "OfferExpired의 개방이 커밋 전이면 같은 슬롯 새 대기 등록은 slot에서 기다렸다가 SLOT_AVAILABLE로 거절되고 대기 행 없이 자리는 (1,0)이다")
  void offerExpiredOpenFirstThenRegisterIsSlotAvailable() throws Exception {
    int day = nextDay++;
    ExpiredCase c = insertExpiredCase(day);
    Long firstUserId = insertUser();
    insertReservation(firstUserId, insertSlot(day, 14, 1, 0), "CONFIRMED");
    Long first = insertWaitlist(firstUserId, c.slotId(), 10);
    Long newcomerId = insertUser();
    UUID eventId = expire(c);

    Map<String, Integer> outcomes = new ConcurrentHashMap<>();
    Ordered ordered =
        uncommittedThen(
            () -> processExpiredRecording(eventId, c, outcomes),
            () -> registerRecording(newcomerId, c.slotId(), outcomes));
    log.info("1b blockedOn={} outcomes={}", ordered.blockedOn(), outcomes);

    assertThat(ordered.failures()).as("예외(교착 등)").isEmpty();
    assertThat(tablesOf(ordered.blockedOn())).as("등록이 기다린 잠금").containsExactly("slot");
    assertThat(outcomes)
        .containsExactlyInAnyOrderEntriesOf(Map.of(PROCESSED, 1, SLOT_AVAILABLE, 1));
    assertThat(inboxCount(eventId)).isEqualTo(1);
    assertThat(waitlistStatus(first)).isEqualTo("SKIPPED_LIMIT");
    assertThat(waitlistCountOf(newcomerId, c.slotId())).as("새 등록자 대기 행").isZero();
    assertThat(successionHeldWaitlistIds(c.slotId())).isEmpty();
    assertThat(slotCounters(c.slotId())).containsExactly(1, 0);
    assertThat(openedEventIds(c.slotId())).containsExactly(eventId.toString());
    assertThat(notifications()).containsExactly(List.of(c.expiredUserId(), "OFFER_EXPIRED"));
  }

  // --- 2. 개방 vs 일반 hold ---

  @Test
  @DisplayName("마감 슬롯의 취소 이벤트 개방이 커밋 전이면 다른 사용자 hold는 slot에서 기다렸다가 열린 자리를 잡아 자리는 (0,0)이다")
  void openFirstThenHoldTakesOpenedSeat() throws Exception {
    CancelCase c = insertCancelCase(nextDay++, 1);
    Long holderId = insertUser();
    UUID eventId = cancel(c.userIds().get(0), c.reservationIds().get(0));
    assertThat(slotCounters(c.slotId())).as("마감·승계 대기 1").containsExactly(0, 1);

    Map<String, Integer> outcomes = new ConcurrentHashMap<>();
    Ordered ordered =
        uncommittedThen(
            () -> processCancelledRecording(eventId, c, 0, outcomes),
            () -> holdRecording(holderId, c.slotId(), outcomes));
    log.info("2a blockedOn={} outcomes={}", ordered.blockedOn(), outcomes);

    assertThat(ordered.failures()).as("예외(교착 등)").isEmpty();
    assertThat(tablesOf(ordered.blockedOn())).as("hold가 기다린 잠금").containsExactly("slot");
    assertThat(outcomes).containsExactlyInAnyOrderEntriesOf(Map.of(PROCESSED, 1, HELD, 1));
    assertThat(slotCounters(c.slotId())).containsExactly(0, 0);
    assertThat(activeReservationStatuses(holderId)).containsExactly("NORMAL:HELD");
    assertThat(openedEventIds(c.slotId())).containsExactly(eventId.toString());
  }

  @Test
  @DisplayName("마감 슬롯의 취소 이벤트 개방과 다른 사용자 5명의 hold가 동시에 오면 교착 없이 HELD는 최대 1건이고 나머지는 SLOT_FULL이다")
  void cancelOpenAndHoldsRace() throws Exception {
    Map<String, Integer> paths = new ConcurrentHashMap<>();
    for (int round = 0; round < RACE_ROUNDS; round++) {
      CancelCase c = insertCancelCase(nextDay++, 1);
      List<Long> holderIds = insertUsers(HOLDERS);
      UUID eventId = cancel(c.userIds().get(0), c.reservationIds().get(0));
      Map<String, Integer> outcomes = new ConcurrentHashMap<>();

      List<Runnable> works = new ArrayList<>();
      works.add(() -> processCancelledRecording(eventId, c, 0, outcomes));
      holderIds.forEach(id -> works.add(() -> holdRecording(id, c.slotId(), outcomes)));
      List<Throwable> failures = raceAll(works);

      assertThat(failures).as("round %d 예외(교착 등)", round).isEmpty();
      paths.merge(assertOpenAndHoldsResult(round, c.slotId(), eventId, outcomes), 1, Integer::sum);
    }
    log.info("2b cancel-open/hold race rounds={} paths={}", RACE_ROUNDS, paths);
  }

  @Test
  @DisplayName(
      "마감 슬롯의 OfferExpired 개방과 다른 사용자 5명의 hold가 동시에 오면 교착 없이 HELD는 최대 1건이고 나머지는 SLOT_FULL이다")
  void offerExpiredOpenAndHoldsRace() throws Exception {
    Map<String, Integer> paths = new ConcurrentHashMap<>();
    for (int round = 0; round < RACE_ROUNDS; round++) {
      ExpiredCase c = insertExpiredCase(nextDay++);
      List<Long> holderIds = insertUsers(HOLDERS);
      UUID eventId = expire(c);
      Map<String, Integer> outcomes = new ConcurrentHashMap<>();

      List<Runnable> works = new ArrayList<>();
      works.add(() -> processExpiredRecording(eventId, c, outcomes));
      holderIds.forEach(id -> works.add(() -> holdRecording(id, c.slotId(), outcomes)));
      List<Throwable> failures = raceAll(works);

      assertThat(failures).as("round %d 예외(교착 등)", round).isEmpty();
      paths.merge(assertOpenAndHoldsResult(round, c.slotId(), eventId, outcomes), 1, Integer::sum);
    }
    log.info("2c offer-expired-open/hold race rounds={} paths={}", RACE_ROUNDS, paths);
  }

  /** hold가 열린 자리를 잡았으면 (0,0), 모두 열리기 전에 SLOT_FULL이었으면 (1,0)이다. 어느 쪽이든 개방은 1번이다. */
  private String assertOpenAndHoldsResult(
      int round, Long slotId, UUID eventId, Map<String, Integer> outcomes) {
    int held = outcomes.getOrDefault(HELD, 0);
    assertThat(held).as("round %d HELD 수 %s", round, outcomes).isLessThanOrEqualTo(1);
    assertThat(outcomes)
        .as("round %d 결과 %s", round, outcomes)
        .containsExactlyInAnyOrderEntriesOf(
            held == 1
                ? Map.of(PROCESSED, 1, HELD, 1, SLOT_FULL, HOLDERS - 1)
                : Map.of(PROCESSED, 1, SLOT_FULL, HOLDERS));
    assertThat(slotCounters(slotId)).as("round %d", round).containsExactly(held == 1 ? 0 : 1, 0);
    assertThat(
            count(
                "SELECT COUNT(*) FROM reservation WHERE slot_id = ? AND type = 'NORMAL' "
                    + "AND status IN ('HELD', 'CONFIRMED')",
                slotId))
        .as("round %d 진행 중 일반 예약", round)
        .isEqualTo(held);
    assertThat(inboxCount(eventId)).isEqualTo(1);
    assertThat(openedEventIds(slotId))
        .as("round %d 개방 이력", round)
        .containsExactly(eventId.toString());
    return held == 1 ? "opened-then-held" : "all-slot-full";
  }

  // --- 3. 같은 이벤트 중복 ---

  @Test
  @DisplayName("같은 취소 이벤트의 개방이 커밋 전이면 중복 처리는 inbox에서 기다렸다가 건너뛰어 개방 1번, remaining은 정확히 1 늘어난다")
  void sameCancelEventOpensOnce() throws Exception {
    CancelCase c = insertCancelCase(nextDay++, 1);
    UUID eventId = cancel(c.userIds().get(0), c.reservationIds().get(0));

    Map<String, Integer> outcomes = new ConcurrentHashMap<>();
    Ordered ordered =
        uncommittedThen(
            () -> processCancelledRecording(eventId, c, 0, outcomes),
            () -> processCancelledRecording(eventId, c, 0, outcomes));
    log.info("3a blockedOn={} outcomes={}", ordered.blockedOn(), outcomes);

    assertThat(ordered.failures()).as("예외(교착 등)").isEmpty();
    assertThat(tablesOf(ordered.blockedOn())).as("중복 처리가 기다린 잠금").containsExactly("inbox");
    assertThat(outcomes).containsExactlyInAnyOrderEntriesOf(Map.of(PROCESSED, 2));
    assertThat(inboxCount(eventId)).isEqualTo(1);
    assertThat(slotCounters(c.slotId())).containsExactly(1, 0);
    assertThat(openedEventIds(c.slotId())).containsExactly(eventId.toString());
    assertThat(notifications()).isEmpty();
  }

  @Test
  @DisplayName("같은 OfferExpired 이벤트를 5개 스레드가 동시에 처리하면 교착 없이 개방 1번, remaining은 정확히 1 늘어난다")
  void sameOfferExpiredEventConcurrentlyOpensOnce() throws Exception {
    for (int round = 0; round < RACE_ROUNDS; round++) {
      ExpiredCase c = insertExpiredCase(nextDay++);
      UUID eventId = expire(c);
      Map<String, Integer> outcomes = new ConcurrentHashMap<>();

      List<Runnable> works = new ArrayList<>();
      for (int i = 0; i < DUPLICATES; i++) {
        works.add(() -> processExpiredRecording(eventId, c, outcomes));
      }
      List<Throwable> failures = raceAll(works);

      assertThat(failures).as("round %d 예외(교착 등)", round).isEmpty();
      assertThat(outcomes)
          .as("round %d", round)
          .containsExactlyInAnyOrderEntriesOf(Map.of(PROCESSED, DUPLICATES));
      assertThat(inboxCount(eventId)).isEqualTo(1);
      assertThat(slotCounters(c.slotId())).as("round %d", round).containsExactly(1, 0);
      assertThat(openedEventIds(c.slotId()))
          .as("round %d 개방 이력", round)
          .containsExactly(eventId.toString());
    }
  }

  // --- 4. 정원 2, 두 확정 취소 이벤트 ---

  @Test
  @DisplayName("정원 2 슬롯의 첫 취소 이벤트 개방이 커밋 전이면 두 번째 개방은 slot에서 기다렸다가 교착 없이 열어 자리는 (2,0), 개방 이력 2행이다")
  void twoCancelOpensSerialized() throws Exception {
    CancelCase c = insertCancelCase(nextDay++, 2);
    UUID first = cancel(c.userIds().get(0), c.reservationIds().get(0));
    UUID second = cancel(c.userIds().get(1), c.reservationIds().get(1));
    assertThat(slotCounters(c.slotId())).containsExactly(0, 2);

    Map<String, Integer> outcomes = new ConcurrentHashMap<>();
    Ordered ordered =
        uncommittedThen(
            () -> processCancelledRecording(first, c, 0, outcomes),
            () -> processCancelledRecording(second, c, 1, outcomes));
    log.info("4a blockedOn={} outcomes={}", ordered.blockedOn(), outcomes);

    assertThat(ordered.failures()).as("예외(교착 등)").isEmpty();
    assertThat(tablesOf(ordered.blockedOn())).as("두 번째 개방이 기다린 잠금").containsExactly("slot");
    assertThat(outcomes).containsExactlyInAnyOrderEntriesOf(Map.of(PROCESSED, 2));
    assertThat(slotCounters(c.slotId())).containsExactly(2, 0);
    assertThat(openedEventIds(c.slotId())).containsExactly(first.toString(), second.toString());
    assertThat(notifications()).isEmpty();
  }

  @Test
  @DisplayName("정원 2 슬롯의 두 확정 취소 이벤트를 동시에 처리하면 교착 없이 둘 다 열어 자리는 (2,0), 개방 이력 2행이다")
  void twoCancelOpensRace() throws Exception {
    for (int round = 0; round < RACE_ROUNDS; round++) {
      CancelCase c = insertCancelCase(nextDay++, 2);
      UUID first = cancel(c.userIds().get(0), c.reservationIds().get(0));
      UUID second = cancel(c.userIds().get(1), c.reservationIds().get(1));
      Map<String, Integer> outcomes = new ConcurrentHashMap<>();

      List<Throwable> failures =
          race(
              () -> processCancelledRecording(first, c, 0, outcomes),
              () -> processCancelledRecording(second, c, 1, outcomes));

      assertThat(failures).as("round %d 예외(교착 등)", round).isEmpty();
      assertThat(outcomes)
          .as("round %d", round)
          .containsExactlyInAnyOrderEntriesOf(Map.of(PROCESSED, 2));
      assertThat(slotCounters(c.slotId())).as("round %d", round).containsExactly(2, 0);
      assertThat(openedEventIds(c.slotId()))
          .as("round %d 개방 이력", round)
          .containsExactlyInAnyOrder(first.toString(), second.toString());
    }
  }

  // --- 5. 개방 vs 다른 확정 취소 ---

  @Test
  @DisplayName("정원 2 슬롯의 개방이 커밋 전이면 다른 확정 취소는 slot에서 기다렸다가 승계 대기 자리를 늘려 자리는 (1,1)이다")
  void openFirstThenOtherCancelWaits() throws Exception {
    CancelCase c = insertCancelCase(nextDay++, 2);
    UUID first = cancel(c.userIds().get(0), c.reservationIds().get(0));

    Map<String, Integer> outcomes = new ConcurrentHashMap<>();
    Ordered ordered =
        uncommittedThen(
            () -> processCancelledRecording(first, c, 0, outcomes),
            () -> cancelRecording(c, 1, outcomes));
    log.info("5a blockedOn={} outcomes={}", ordered.blockedOn(), outcomes);

    assertThat(ordered.failures()).as("예외(교착 등)").isEmpty();
    assertThat(tablesOf(ordered.blockedOn())).as("취소가 기다린 잠금").containsExactly("slot");
    assertOpenAndOtherCancel(c, first, outcomes);
  }

  @Test
  @DisplayName("정원 2 슬롯의 다른 확정 취소가 커밋 전이면 개방은 slot에서 기다렸다가 자리 1개만 열어 자리는 (1,1)이다")
  void otherCancelFirstThenOpenWaits() throws Exception {
    CancelCase c = insertCancelCase(nextDay++, 2);
    UUID first = cancel(c.userIds().get(0), c.reservationIds().get(0));

    Map<String, Integer> outcomes = new ConcurrentHashMap<>();
    Ordered ordered =
        uncommittedThen(
            () -> cancelRecording(c, 1, outcomes),
            () -> processCancelledRecording(first, c, 0, outcomes));
    log.info("5b blockedOn={} outcomes={}", ordered.blockedOn(), outcomes);

    assertThat(ordered.failures()).as("예외(교착 등)").isEmpty();
    assertThat(tablesOf(ordered.blockedOn())).as("개방이 기다린 잠금").containsExactly("slot");
    assertOpenAndOtherCancel(c, first, outcomes);
  }

  @Test
  @DisplayName("정원 2 슬롯의 개방과 다른 확정 취소가 동시에 오면 교착 없이 자리는 (1,1)이고 두 번째 이벤트를 처리하면 (2,0)이다")
  void openAndOtherCancelRace() throws Exception {
    for (int round = 0; round < RACE_ROUNDS; round++) {
      CancelCase c = insertCancelCase(nextDay++, 2);
      UUID first = cancel(c.userIds().get(0), c.reservationIds().get(0));
      Map<String, Integer> outcomes = new ConcurrentHashMap<>();

      List<Throwable> failures =
          race(
              () -> processCancelledRecording(first, c, 0, outcomes),
              () -> cancelRecording(c, 1, outcomes));

      assertThat(failures).as("round %d 예외(교착 등)", round).isEmpty();
      assertOpenAndOtherCancel(c, first, outcomes);
    }
  }

  /** 첫 이벤트로 1개가 열리고 두 번째 취소가 승계 대기 1개를 남긴다. 두 번째 이벤트까지 처리하면 둘 다 열린다. */
  private void assertOpenAndOtherCancel(CancelCase c, UUID first, Map<String, Integer> outcomes) {
    assertThat(outcomes).containsExactlyInAnyOrderEntriesOf(Map.of(PROCESSED, 1, CANCELLED, 1));
    assertThat(slotCounters(c.slotId())).containsExactly(1, 1);
    assertThat(reservationStatus(c.reservationIds().get(1))).isEqualTo("CANCELLED");
    assertThat(openedEventIds(c.slotId())).containsExactly(first.toString());

    UUID second = latestCancelledEventId(c.reservationIds().get(1));
    process(second, c.slotId(), c.reservationIds().get(1));

    assertThat(slotCounters(c.slotId())).containsExactly(2, 0);
    assertThat(openedEventIds(c.slotId())).containsExactly(first.toString(), second.toString());
    assertThat(notifications()).isEmpty();
  }

  // --- 경우별 준비 ---

  /** 정원 capacity 슬롯을 사용자 capacity명이 모두 확정한 상태. 취소는 각 테스트가 한다. */
  private record CancelCase(Long slotId, List<Long> userIds, List<Long> reservationIds) {}

  private CancelCase insertCancelCase(int day, int capacity) {
    Long slotId = insertSlot(day, 10, capacity, 0);
    List<Long> userIds = new ArrayList<>();
    List<Long> reservationIds = new ArrayList<>();
    for (int i = 0; i < capacity; i++) {
      Long userId = insertUser();
      userIds.add(userId);
      reservationIds.add(insertConfirmedWithPayment(userId, slotId));
    }
    return new CancelCase(slotId, userIds, reservationIds);
  }

  /** 정원 1 슬롯의 기한 지난 승계 HELD. 만료는 각 테스트가 한다. */
  private record ExpiredCase(
      Long slotId, Long expiredUserId, Long reservationId, Long waitlistId) {}

  private ExpiredCase insertExpiredCase(int day) {
    Long slotId = insertSlot(day, 10, 1, 0);
    Long userId = insertUser();
    jdbcTemplate.update(
        "INSERT INTO waitlist (user_id, slot_id, status, offered_at, created_at) "
            + "VALUES (?, ?, 'OFFERED', NOW(6) - INTERVAL 1 MINUTE, NOW(6) - INTERVAL 60 SECOND)",
        userId,
        slotId);
    Long waitlistId = lastId("waitlist");
    jdbcTemplate.update(
        "INSERT INTO reservation (reservation_no, user_id, slot_id, type, waitlist_id, expires_at, status) "
            + "VALUES (?, ?, ?, 'SUCCESSION', ?, NOW(6) - INTERVAL 1 SECOND, 'HELD')",
        nextReservationNo(),
        userId,
        slotId,
        waitlistId);
    return new ExpiredCase(slotId, userId, lastId("reservation"), waitlistId);
  }

  // --- 실행 ---

  /** 실제 확정 취소로 승계 대기 자리와 outbox 이벤트를 만들고 eventId를 돌려준다. */
  private UUID cancel(Long userId, Long reservationId) {
    reservationService.cancel(userId, reservationId);
    return latestCancelledEventId(reservationId);
  }

  /** 실제 만료로 승계 대기 자리와 OfferExpired를 만들고 eventId를 돌려준다. */
  private UUID expire(ExpiredCase c) {
    reservationExpiryService.expire(c.reservationId());
    assertThat(slotCounters(c.slotId())).as("만료 뒤 마감·승계 대기 1").containsExactly(0, 1);
    return UUID.fromString(
        jdbcTemplate.queryForObject(
            "SELECT event_id FROM outbox WHERE event_type = 'OfferExpired' "
                + "AND JSON_EXTRACT(payload, '$.reservationId') = ?",
            String.class,
            c.reservationId()));
  }

  private void process(UUID eventId, Long slotId, Long cancelledReservationId) {
    inboxService.process(
        new ReceivedEvent(
            eventId, slotId, new ReservationCancelledPayload(cancelledReservationId)));
  }

  private void processCancelledRecording(
      UUID eventId, CancelCase c, int index, Map<String, Integer> outcomes) {
    recordProcessed(outcomes, () -> process(eventId, c.slotId(), c.reservationIds().get(index)));
  }

  private void processExpiredRecording(UUID eventId, ExpiredCase c, Map<String, Integer> outcomes) {
    recordProcessed(
        outcomes,
        () ->
            inboxService.process(
                new ReceivedEvent(
                    eventId,
                    c.slotId(),
                    new OfferExpiredPayload(c.reservationId(), c.waitlistId()))));
  }

  /** 처리를 센다. 잠그지 못한 사람이 1순위면 RETRY_NEEDED다. 그 밖의 예외는 그대로 던진다. */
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

  private void holdRecording(Long userId, Long slotId, Map<String, Integer> outcomes) {
    recordOutcome(outcomes, HELD, () -> reservationService.hold(userId, slotId));
  }

  private void registerRecording(Long userId, Long slotId, Map<String, Integer> outcomes) {
    recordOutcome(outcomes, REGISTERED, () -> waitlistService.register(userId, slotId));
  }

  private void cancelRecording(CancelCase c, int index, Map<String, Integer> outcomes) {
    recordOutcome(
        outcomes,
        CANCELLED,
        () -> reservationService.cancel(c.userIds().get(index), c.reservationIds().get(index)));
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

  /** 순서를 고정한 두 작업의 예외와, 나중 작업이 기다린 잠금. */
  private record Ordered(List<Throwable> failures, List<Map<String, Object>> blockedOn) {}

  /** first를 커밋 전까지 실행해 두고 second를 출발시켜 잠금을 기다리는 것을 본 뒤 first를 커밋한다. */
  private Ordered uncommittedThen(Runnable first, Runnable second) throws Exception {
    CountDownLatch uncommitted = new CountDownLatch(1);
    CountDownLatch commit = new CountDownLatch(1);
    CountDownLatch startSecond = new CountDownLatch(1);
    List<Map<String, Object>> blockedOn = new ArrayList<>();
    List<Future<?>> futures = new ArrayList<>();
    futures.add(submitUncommitted(uncommitted, commit, first));
    futures.add(executor.submit(afterLatch(startSecond, second)));
    try {
      awaitLatch(uncommitted);
      startSecond.countDown();
      awaitLockWaits(1);
      blockedOn.addAll(lockWaitDetails());
      commit.countDown();
    } finally {
      startSecond.countDown();
      commit.countDown();
    }
    return new Ordered(failuresOf(futures), blockedOn);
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

  /** docs/erd.md 정합성 검사 쿼리 ①·②·③·④·⑥. */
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
                SELECT s.id FROM slot s WHERE s.pending_assignment > 0 AND s.updated_at < NOW(6) - INTERVAL 1 MINUTE
                AND NOT EXISTS (SELECT 1 FROM waitlist w WHERE w.slot_id = s.id AND w.status = 'OFFERED')
                """))
        .as("⑥ 승계 멈춤")
        .isEmpty();
  }

  // --- 조회 ---

  /**
   * 이 슬롯의 SLOT 이력 event_id를 id 순으로 돌려준다. SLOT 이력은 모두 개방(from=to=ACTIVE, WAITLIST_EXHAUSTED)이어야
   * 한다.
   */
  private List<String> openedEventIds(Long slotId) {
    assertThat(
            jdbcTemplate.queryForList(
                "SELECT CONCAT(from_status, ':', to_status, ':', reason) FROM status_history "
                    + "WHERE target_type = 'SLOT' AND target_id = ?",
                String.class,
                slotId))
        .as("SLOT 이력 종류")
        .allMatch("ACTIVE:ACTIVE:WAITLIST_EXHAUSTED"::equals);
    return jdbcTemplate.queryForList(
        "SELECT event_id FROM status_history WHERE target_type = 'SLOT' AND target_id = ? ORDER BY id",
        String.class,
        slotId);
  }

  private String waitlistStatus(Long waitlistId) {
    return jdbcTemplate.queryForObject(
        "SELECT status FROM waitlist WHERE id = ?", String.class, waitlistId);
  }

  private int waitlistCountOf(Long userId, Long slotId) {
    return count("SELECT COUNT(*) FROM waitlist WHERE user_id = ? AND slot_id = ?", userId, slotId);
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

  private UUID latestCancelledEventId(Long reservationId) {
    return UUID.fromString(
        jdbcTemplate.queryForObject(
            "SELECT event_id FROM outbox WHERE event_type = 'ReservationCancelled' "
                + "AND JSON_EXTRACT(payload, '$.reservationId') = ?",
            String.class,
            reservationId));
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
    String key = "exhaust-cc-" + UUID.randomUUID().toString().substring(0, 8);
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

  private List<Long> insertUsers(int n) {
    List<Long> ids = new ArrayList<>();
    for (int i = 0; i < n; i++) {
      ids.add(insertUser());
    }
    return ids;
  }

  private Long insertUser() {
    String email = "exhaust-cc-" + UUID.randomUUID() + "@example.com";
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
        "exhaust-cc-" + UUID.randomUUID());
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
    return "FP-WEX-%06d".formatted(++sequence);
  }

  private Long lastId(String table) {
    return jdbcTemplate.queryForObject("SELECT MAX(id) FROM " + table, Long.class);
  }
}
