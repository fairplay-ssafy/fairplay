package com.fairplay.event;

import static org.assertj.core.api.Assertions.assertThat;

import com.fairplay.TestcontainersConfiguration;
import com.fairplay.event.payload.OfferExpiredPayload;
import com.fairplay.event.payload.ReservationCancelledPayload;
import com.fairplay.global.error.BusinessException;
import com.fairplay.reservation.ReservationService;
import com.fairplay.waitlist.WaitlistService;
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
 * 승계 배정 포기(#45)와 같은 슬롯의 승계 처리가 겹칠 때의 동시성 테스트. 포기 자체의 경합(만료·결제·같은 날 임시 예약)은
 * reservation 패키지의 ReservationAbandonConcurrencyTest가 본다.
 *
 * <p>포기는 실제 {@link ReservationService#abandon}, 배정은 실제 경로({@link InboxService#process} → {@code
 * ReservationCancelledHandler}·{@code OfferExpiredHandler} → {@code SuccessionService}), 대기 등록은 {@link
 * WaitlistService#register}로 돌린다. 교착은 각 스레드의 예외와 InnoDB 교착 카운터로, 끝날 때마다 docs/erd.md 정합성 검사 ①~④가
 * 0행인지 본다.
 *
 * <p>컨텍스트(MySQL·Kafka 컨테이너)를 함께 쓰도록 설정을 SuccessionExpiryConcurrencyTest와 똑같이 둔다.
 */
@SpringBootTest(properties = "spring.datasource.hikari.maximum-pool-size=30")
@Import(TestcontainersConfiguration.class)
class SuccessionAbandonConcurrencyTest {

  private static final Logger log = LoggerFactory.getLogger(SuccessionAbandonConcurrencyTest.class);
  private static final long TIMEOUT_SECONDS = 30;
  private static final int RACE_ROUNDS = 10;
  private static final int THREADS = 10;
  private static final String NOT_LOCKED_MESSAGE = "first waiting user was not locked";

  private static final String ABANDONED = "ABANDONED";
  private static final String PROCESSED = "PROCESSED";
  private static final String REGISTERED = "REGISTERED";
  private static final String RETRY_NEEDED = "RETRY_NEEDED";

  @Autowired InboxService inboxService;
  @Autowired ReservationService reservationService;
  @Autowired WaitlistService waitlistService;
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
    rootJdbcTemplate =
        new JdbcTemplate(
            new DriverManagerDataSource(
                mysqlContainer.getJdbcUrl(), "root", mysqlContainer.getPassword()));
    deleteAll();
    spaceId = insertSpace();
    nextDay = 1;
    executor = Executors.newFixedThreadPool(THREADS);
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

  // --- 7. 승계 포기 vs 같은 슬롯 ReservationCancelled 배정·대기 등록 ---

  /**
   * 정원 2 슬롯: U의 승계 HELD, 확정 취소로 생긴 승계 대기 자리 1(ReservationCancelled), 대기 1·2순위. U의 포기, 취소 이벤트 배정, 새
   * 사용자 N의 대기 등록이 한꺼번에 온다. 그 뒤 포기가 만든 OfferExpired를 처리하면 1·2순위가 OFFERED, 자리 수는 0이다.
   */
  @Test
  @DisplayName(
      "승계 포기와 같은 슬롯의 취소 이벤트 배정·대기 등록이 동시에 오면 교착 없이 셋 다 성공하고, OfferExpired 처리 뒤 1·2순위만 OFFERED·pending 0이다")
  void abandonCancelledAssignmentAndRegisterRace() throws Exception {
    for (int round = 0; round < RACE_ROUNDS; round++) {
      SlotCase c = insertSlotCase();
      Map<String, Integer> outcomes = new ConcurrentHashMap<>();
      List<Throwable> failures =
          raceAll(
              List.of(
                  () -> abandon(c, outcomes),
                  () -> processCancelled(c, outcomes),
                  () -> register(c, outcomes)));

      assertThat(failures).as("round %d 예외(교착 등)", round).isEmpty();
      assertThat(outcomes)
          .as("round %d", round)
          .containsExactlyInAnyOrderEntriesOf(Map.of(ABANDONED, 1, PROCESSED, 1, REGISTERED, 1));
      Long newcomer = waitlistIdOf(c.newcomerId(), c.slotId());
      // 포기가 pending +1, 취소 이벤트 배정이 1순위에게 -1
      assertThat(waitlistStatuses(c.abandonedWaitlist(), c.first(), c.second(), newcomer))
          .as("round %d", round)
          .containsExactly("OFFER_EXPIRED", "OFFERED", "WAITING", "WAITING");
      assertThat(slotCounters(c.slotId())).as("round %d", round).containsExactly(0, 1);
      assertThat(offerExpiredOutboxCount(c.abandonedReservation())).isEqualTo(1);

      // 포기가 남긴 OfferExpired를 처리한다 (OutboxPoller → Consumer에 해당)
      UUID offerExpired = offerExpiredEventId(c.abandonedReservation());
      processOfferExpired(c, offerExpired);

      assertThat(waitlistStatuses(c.abandonedWaitlist(), c.first(), c.second(), newcomer))
          .as("round %d", round)
          .containsExactly("OFFER_EXPIRED", "OFFERED", "OFFERED", "WAITING");
      assertThat(successionHeldWaitlistIds(c.slotId()))
          .containsExactlyInAnyOrder(c.first(), c.second());
      assertThat(slotCounters(c.slotId())).containsExactly(0, 0);
      assertThat(inboxCount(c.cancelledEvent())).isEqualTo(1);
      assertThat(inboxCount(offerExpired)).isEqualTo(1);
      assertThat(
              notificationsOf(c.cancellerId(), c.abandonerId(), c.firstUserId(), c.secondUserId()))
          .as("포기한 본인 알림 없음")
          .containsExactlyInAnyOrder(
              List.of(c.cancellerId(), "HANDED_OVER"),
              List.of(c.firstUserId(), "OFFERED"),
              List.of(c.secondUserId(), "OFFERED"));
      assertThat(abandonHistories(c))
          .containsExactly("RESERVATION:EXPIRED:ABANDONED", "WAITLIST:OFFER_EXPIRED:ABANDONED");
    }
    log.info("7a abandon/cancel/register race rounds={}", RACE_ROUNDS);
  }

  /**
   * 승계 포기로 생긴 OfferExpired와 같은 슬롯의 ReservationCancelled를 동시에 처리하는 동안 새 사용자가 대기를 등록한다. 새 등록자는
   * 1·2순위 뒤라 재시도가 필요 없고, 1·2순위가 하나씩 OFFERED다.
   */
  @Test
  @DisplayName("포기로 생긴 OfferExpired와 같은 슬롯 취소 이벤트를 대기 등록과 함께 동시에 처리해도 교착 없이 1·2순위만 OFFERED다")
  void offerExpiredFromAbandonAndCancelledRace() throws Exception {
    for (int round = 0; round < RACE_ROUNDS; round++) {
      SlotCase c = insertSlotCase();
      reservationService.abandon(c.abandonerId(), c.abandonedReservation());
      UUID offerExpired = offerExpiredEventId(c.abandonedReservation());
      Map<String, Integer> outcomes = new ConcurrentHashMap<>();
      List<Throwable> failures =
          raceAll(
              List.of(
                  () -> recordProcessed(outcomes, () -> processOfferExpired(c, offerExpired)),
                  () -> processCancelled(c, outcomes),
                  () -> register(c, outcomes)));

      assertThat(failures).as("round %d 예외(교착 등)", round).isEmpty();
      assertThat(outcomes)
          .as("round %d", round)
          .containsExactlyInAnyOrderEntriesOf(Map.of(PROCESSED, 2, REGISTERED, 1));
      Long newcomer = waitlistIdOf(c.newcomerId(), c.slotId());
      assertThat(waitlistStatuses(c.abandonedWaitlist(), c.first(), c.second(), newcomer))
          .as("round %d", round)
          .containsExactly("OFFER_EXPIRED", "OFFERED", "OFFERED", "WAITING");
      assertThat(slotCounters(c.slotId())).as("round %d", round).containsExactly(0, 0);
      assertThat(inboxCount(offerExpired)).isEqualTo(1);
      assertThat(inboxCount(c.cancelledEvent())).isEqualTo(1);
    }
  }

  // --- 1·2 보강: 포기가 만든 OfferExpired는 한 번만 배정한다 ---

  @Test
  @DisplayName(
      "승계 포기로 생긴 같은 OfferExpired를 네 스레드가 동시에 처리해도 inbox 1행, 다음 순번 1명만 OFFERED, 포기한 본인 알림은 없다")
  void sameOfferExpiredFromAbandonAssignsOnce() throws Exception {
    for (int round = 0; round < RACE_ROUNDS; round++) {
      SlotCase c = insertSlotCase();
      reservationService.abandon(c.abandonerId(), c.abandonedReservation());
      UUID offerExpired = offerExpiredEventId(c.abandonedReservation());
      Map<String, Integer> outcomes = new ConcurrentHashMap<>();
      List<Runnable> calls = new ArrayList<>();
      for (int i = 0; i < 4; i++) {
        calls.add(() -> recordProcessed(outcomes, () -> processOfferExpired(c, offerExpired)));
      }
      List<Throwable> failures = raceAll(calls);

      assertThat(failures).as("round %d 예외(교착 등)", round).isEmpty();
      assertThat(outcomes)
          .as("round %d", round)
          .containsExactlyInAnyOrderEntriesOf(Map.of(PROCESSED, 4));
      assertThat(inboxCount(offerExpired)).isEqualTo(1);
      assertThat(waitlistStatuses(c.abandonedWaitlist(), c.first(), c.second()))
          .containsExactly("OFFER_EXPIRED", "OFFERED", "WAITING");
      // 취소 이벤트는 아직 처리 전이라 그 몫 1자리가 남는다
      assertThat(slotCounters(c.slotId())).containsExactly(0, 1);
      assertThat(eventHistoryCount(offerExpired)).as("포기 2 + 배정 2").isEqualTo(4);
      assertThat(notificationsOf(c.abandonerId(), c.firstUserId()))
          .containsExactly(List.of(c.firstUserId(), "OFFERED"));
      // 남은 취소 이벤트도 처리해 다음 라운드 전에 ⑥에 걸릴 자리를 남기지 않는다
      processCancelled(c, new ConcurrentHashMap<>());
      assertThat(slotCounters(c.slotId())).containsExactly(0, 0);
    }
  }

  // --- 준비 ---

  private record SlotCase(
      Long slotId,
      Long cancellerId,
      Long cancelledReservation,
      UUID cancelledEvent,
      Long abandonerId,
      Long abandonedReservation,
      Long abandonedWaitlist,
      Long firstUserId,
      Long first,
      Long secondUserId,
      Long second,
      Long newcomerId) {}

  private SlotCase insertSlotCase() {
    Long slotId = insertSlot(nextDay++, 10, 2, 0);
    Long cancellerId = insertUser();
    Long cancelled = insertConfirmedWithPayment(cancellerId, slotId);
    Long abandonerId = insertUser();
    jdbcTemplate.update(
        "INSERT INTO waitlist (user_id, slot_id, status, offered_at, created_at) "
            + "VALUES (?, ?, 'OFFERED', NOW(6) - INTERVAL 1 MINUTE, NOW(6) - INTERVAL 60 SECOND)",
        abandonerId,
        slotId);
    Long abandonedWaitlist = lastId("waitlist");
    jdbcTemplate.update(
        "INSERT INTO reservation (reservation_no, user_id, slot_id, type, waitlist_id, expires_at, status) "
            + "VALUES (?, ?, ?, 'SUCCESSION', ?, NOW(6) + INTERVAL 10 MINUTE, 'HELD')",
        nextReservationNo(),
        abandonerId,
        slotId,
        abandonedWaitlist);
    Long abandonedReservation = lastId("reservation");
    Long firstUserId = insertUser();
    Long first = insertWaitlist(firstUserId, slotId, 30);
    Long secondUserId = insertUser();
    Long second = insertWaitlist(secondUserId, slotId, 20);
    Long newcomerId = insertUser();
    reservationService.cancel(cancellerId, cancelled);
    UUID cancelledEvent =
        UUID.fromString(
            jdbcTemplate.queryForObject(
                "SELECT event_id FROM outbox WHERE event_type = 'ReservationCancelled' "
                    + "AND JSON_EXTRACT(payload, '$.reservationId') = ?",
                String.class,
                cancelled));
    assertThat(slotCounters(slotId)).containsExactly(0, 1);
    return new SlotCase(
        slotId,
        cancellerId,
        cancelled,
        cancelledEvent,
        abandonerId,
        abandonedReservation,
        abandonedWaitlist,
        firstUserId,
        first,
        secondUserId,
        second,
        newcomerId);
  }

  // --- 실행 ---

  private void abandon(SlotCase c, Map<String, Integer> outcomes) {
    recordOutcome(
        outcomes,
        ABANDONED,
        () -> reservationService.abandon(c.abandonerId(), c.abandonedReservation()));
  }

  private void processCancelled(SlotCase c, Map<String, Integer> outcomes) {
    recordProcessed(
        outcomes,
        () ->
            inboxService.process(
                new ReceivedEvent(
                    c.cancelledEvent(),
                    c.slotId(),
                    new ReservationCancelledPayload(c.cancelledReservation()))));
  }

  private void processOfferExpired(SlotCase c, UUID eventId) {
    inboxService.process(
        new ReceivedEvent(
            eventId,
            c.slotId(),
            new OfferExpiredPayload(c.abandonedReservation(), c.abandonedWaitlist())));
  }

  private void register(SlotCase c, Map<String, Integer> outcomes) {
    recordOutcome(outcomes, REGISTERED, () -> waitlistService.register(c.newcomerId(), c.slotId()));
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

  /** 성공이면 okLabel, 업무 오류면 오류 코드로 센다. 그 밖의 예외(교착 등)는 그대로 던진다. */
  private static void recordOutcome(Map<String, Integer> outcomes, String okLabel, Runnable work) {
    try {
      work.run();
      outcomes.merge(okLabel, 1, Integer::sum);
    } catch (BusinessException e) {
      outcomes.merge(e.getErrorCode().name(), 1, Integer::sum);
    }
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

  private static Callable<Void> startTogether(
      CountDownLatch ready, CountDownLatch start, Runnable work) {
    return () -> {
      ready.countDown();
      if (!start.await(TIMEOUT_SECONDS, TimeUnit.SECONDS)) {
        throw new IllegalStateException("latch 대기 시간이 초과됐다");
      }
      work.run();
      return null;
    };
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

  /** 포기한 승계 예약·대기의 이력 "대상:to:reason". */
  private List<String> abandonHistories(SlotCase c) {
    return jdbcTemplate.queryForList(
        "SELECT CONCAT(target_type, ':', to_status, ':', COALESCE(reason, '')) FROM status_history "
            + "WHERE (target_type = 'RESERVATION' AND target_id = ?) "
            + "OR (target_type = 'WAITLIST' AND target_id = ?) ORDER BY id",
        String.class,
        c.abandonedReservation(),
        c.abandonedWaitlist());
  }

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

  /** 이 사용자들이 받은 알림 [user_id, type]. */
  private List<List<Object>> notificationsOf(Long... userIds) {
    List<Long> ids = List.of(userIds);
    return jdbcTemplate
        .query(
            "SELECT user_id, type FROM notification ORDER BY id",
            (rs, rowNum) -> List.<Object>of(rs.getLong(1), rs.getString(2)))
        .stream()
        .filter(row -> ids.contains((Long) row.get(0)))
        .toList();
  }

  private int offerExpiredOutboxCount(Long reservationId) {
    return count(
        "SELECT COUNT(*) FROM outbox WHERE event_type = 'OfferExpired' "
            + "AND JSON_EXTRACT(payload, '$.reservationId') = ?",
        reservationId);
  }

  private UUID offerExpiredEventId(Long reservationId) {
    return UUID.fromString(
        jdbcTemplate.queryForObject(
            "SELECT event_id FROM outbox WHERE event_type = 'OfferExpired' "
                + "AND JSON_EXTRACT(payload, '$.reservationId') = ?",
            String.class,
            reservationId));
  }

  private int eventHistoryCount(UUID eventId) {
    return count("SELECT COUNT(*) FROM status_history WHERE event_id = ?", eventId.toString());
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

  // --- 데이터 ---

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
    String key = "succ-abn-cc-" + UUID.randomUUID().toString().substring(0, 8);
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
    String email = "succ-abn-cc-" + UUID.randomUUID() + "@example.com";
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

  private Long insertConfirmedWithPayment(Long userId, Long slotId) {
    jdbcTemplate.update(
        "INSERT INTO reservation (reservation_no, user_id, slot_id, type, expires_at, status) "
            + "VALUES (?, ?, ?, 'NORMAL', NOW(6) + INTERVAL 10 MINUTE, 'CONFIRMED')",
        nextReservationNo(),
        userId,
        slotId);
    Long reservationId = lastId("reservation");
    jdbcTemplate.update(
        "INSERT INTO payment (reservation_id, idempotency_key, scenario, amount, status) "
            + "VALUES (?, ?, 'APPROVE', 6000, 'APPROVED')",
        reservationId,
        "succ-abn-cc-" + UUID.randomUUID());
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
    return "FP-SAB-%06d".formatted(++sequence);
  }

  private Long lastId(String table) {
    return jdbcTemplate.queryForObject("SELECT MAX(id) FROM " + table, Long.class);
  }
}
