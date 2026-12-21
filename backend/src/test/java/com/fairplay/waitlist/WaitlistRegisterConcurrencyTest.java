package com.fairplay.waitlist;

import static org.assertj.core.api.Assertions.assertThat;

import com.fairplay.TestcontainersConfiguration;
import com.fairplay.global.error.BusinessException;
import com.fairplay.reservation.ReservationService;
import com.fairplay.waitlist.domain.WaitlistStatus;
import com.fairplay.waitlist.dto.WaitlistResponse;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.stream.IntStream;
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
 * 대기 등록 동시성 테스트.
 *
 * <p>테스트가 경합하는 행을 먼저 잠그고, 모든 요청이 DB에서 잠금을 기다리는 것을 확인한 뒤 커밋한다. 컨텍스트(MySQL·Kafka 컨테이너)를 함께
 * 쓰도록 설정을 ReservationHoldConcurrencyTest와 똑같이 둔다.
 */
@SpringBootTest(properties = "spring.datasource.hikari.maximum-pool-size=30")
@Import(TestcontainersConfiguration.class)
class WaitlistRegisterConcurrencyTest {

  private static final long TIMEOUT_SECONDS = 30;
  private static final long POLL_MILLIS = 100;
  private static final String REGISTERED = "REGISTERED";

  @Autowired WaitlistService waitlistService;
  @Autowired ReservationService reservationService;
  @Autowired TransactionTemplate transactionTemplate;
  @Autowired JdbcTemplate jdbcTemplate;
  @Autowired MySQLContainer<?> mysqlContainer;

  private JdbcTemplate rootJdbcTemplate;
  private Long spaceId;

  @BeforeEach
  void setUp() {
    // 잠금 대기 조회(performance_schema)는 일반 사용자에게 권한이 없다. Testcontainers의 root 비밀번호는 일반 사용자와 같다.
    rootJdbcTemplate =
        new JdbcTemplate(
            new DriverManagerDataSource(
                mysqlContainer.getJdbcUrl(), "root", mysqlContainer.getPassword()));
    deleteAll();
    spaceId = insertSpace();
  }

  /** 정합성 검사 뒤에, 컨텍스트를 함께 쓰는 다른 테스트가 slot·users를 지울 수 있게 행을 남기지 않는다. */
  @AfterEach
  void tearDown() {
    try {
      assertConsistencyQueriesReturnNoRows();
    } finally {
      deleteAll();
    }
  }

  @Test
  @DisplayName("같은 사용자가 마감 슬롯 4곳에 동시에 등록하면 3건만 성공하고 1건은 WAITLIST_LIMIT_EXCEEDED다")
  void onlyThreeWaitlistsPerUser() throws Exception {
    Long userId = insertUser();
    List<RegisterRequest> requests = new ArrayList<>();
    for (int daysLater = 1; daysLater <= 4; daysLater++) {
      requests.add(new RegisterRequest(userId, insertFullSlot(daysLater)));
    }

    Outcomes outcomes = registerConcurrently(requests, () -> lockUser(userId));

    assertThat(outcomes.counts())
        .containsExactlyInAnyOrderEntriesOf(Map.of(REGISTERED, 3, "WAITLIST_LIMIT_EXCEEDED", 1));
    assertThat(outcomes.responses()).extracting(WaitlistResponse::rank).containsOnly(1);
    assertOnlyRegisteredWaitlists(outcomes);
    assertThat(count("status_history")).isEqualTo(3);
  }

  @Test
  @DisplayName("같은 사용자가 같은 슬롯에 동시에 2번 등록하면 1건만 성공하고 1건은 WAITLIST_DUPLICATE다")
  void duplicateRegistrationIsRejected() throws Exception {
    Long userId = insertUser();
    Long slotId = insertFullSlot(1);

    Outcomes outcomes =
        registerConcurrently(
            Collections.nCopies(2, new RegisterRequest(userId, slotId)), () -> lockUser(userId));

    assertThat(outcomes.counts())
        .containsExactlyInAnyOrderEntriesOf(Map.of(REGISTERED, 1, "WAITLIST_DUPLICATE", 1));
    assertThat(outcomes.responses()).extracting(WaitlistResponse::rank).containsExactly(1);
    assertOnlyRegisteredWaitlists(outcomes);
    assertThat(count("status_history")).isEqualTo(1);
  }

  @Test
  @DisplayName("20명이 같은 슬롯에 동시에 등록하면 순번이 1~20으로 겹치지 않고 등록 시각·id 순서와 같다")
  void ranksAreUniqueAndOrdered() throws Exception {
    Long slotId = insertFullSlot(1);
    List<RegisterRequest> requests = new ArrayList<>();
    for (int i = 0; i < 20; i++) {
      requests.add(new RegisterRequest(insertUser(), slotId));
    }

    Outcomes outcomes = registerConcurrently(requests, () -> lockSlot(slotId));

    assertThat(outcomes.counts()).containsExactlyInAnyOrderEntriesOf(Map.of(REGISTERED, 20));
    List<WaitlistResponse> byRank =
        outcomes.responses().stream()
            .sorted(Comparator.comparingInt(WaitlistResponse::rank))
            .toList();
    assertThat(byRank)
        .extracting(WaitlistResponse::rank)
        .containsExactlyElementsOf(IntStream.rangeClosed(1, 20).boxed().toList());
    assertThat(byRank).allSatisfy(r -> assertThat(r.ahead()).isEqualTo(r.rank() - 1));
    assertThat(byRank)
        .extracting(WaitlistResponse::waitlistId)
        .containsExactlyElementsOf(
            jdbcTemplate.queryForList(
                "SELECT id FROM waitlist WHERE slot_id = ? ORDER BY created_at, id",
                Long.class,
                slotId));
    assertOnlyRegisteredWaitlists(outcomes);
    assertThat(count("status_history")).isEqualTo(20);
  }

  /** 일반 개방(#72)이 아직 없어서 같은 자리 이동(pending_assignment → remaining)을 SQL로 흉내 낸다. */
  @Test
  @DisplayName("자리를 여는 트랜잭션이 커밋되기를 기다린 등록은 SLOT_AVAILABLE이고 대기를 남기지 않는다")
  void rejectsWhenSeatOpensWhileWaiting() throws Exception {
    Long slotId = insertSlot(1, 0, 1);

    Outcomes outcomes =
        registerConcurrently(
            List.of(new RegisterRequest(insertUser(), slotId)),
            () ->
                assertThat(
                        jdbcTemplate.update(
                            "UPDATE slot SET pending_assignment = pending_assignment - 1, "
                                + "remaining = remaining + 1 "
                                + "WHERE id = ? AND pending_assignment > 0",
                            slotId))
                    .isEqualTo(1));

    assertThat(outcomes.counts()).containsExactlyInAnyOrderEntriesOf(Map.of("SLOT_AVAILABLE", 1));
    assertThat(slotCounters(slotId)).containsExactly(1, 0);
    assertThat(count("waitlist")).isZero();
    assertThat(count("status_history")).isZero();
  }

  @Test
  @DisplayName("마지막 자리 HOLD가 커밋되기를 기다린 다른 사람의 등록은 WAITING 1번이다")
  void registersWhenLastSeatIsHeldWhileWaiting() throws Exception {
    Long holderId = insertUser();
    Long slotId = insertSlot(1, 1, 0);

    Outcomes outcomes =
        registerConcurrently(
            List.of(new RegisterRequest(insertUser(), slotId)),
            () -> assertThat(reservationService.hold(holderId, slotId).created()).isTrue());

    assertThat(outcomes.counts()).containsExactlyInAnyOrderEntriesOf(Map.of(REGISTERED, 1));
    assertThat(outcomes.responses()).extracting(WaitlistResponse::rank).containsExactly(1);
    assertThat(slotCounters(slotId)).containsExactly(0, 0);
    assertThat(
            jdbcTemplate.queryForList(
                "SELECT status FROM reservation WHERE slot_id = ? AND user_id = ?",
                String.class,
                slotId,
                holderId))
        .containsExactly("HELD");
    assertOnlyRegisteredWaitlists(outcomes);
    assertThat(count("status_history")).as("HOLD 1행 + 대기 1행").isEqualTo(2);
  }

  /**
   * 먼저 경합 행을 바꾸거나 잠근 트랜잭션을 열어 두고 요청을 한꺼번에 출발시킨다. 모두 잠금 대기에 들어간 것을 확인한 뒤 커밋한다.
   * BusinessException만 오류 코드별로 세고, 교착 같은 다른 예외는 Future.get()에서 그대로 던져 테스트를 실패시킨다.
   */
  private Outcomes registerConcurrently(List<RegisterRequest> requests, Runnable lockingWork)
      throws Exception {
    Map<String, Integer> counts = new ConcurrentHashMap<>();
    CountDownLatch ready = new CountDownLatch(requests.size());
    CountDownLatch start = new CountDownLatch(1);
    ExecutorService executor = Executors.newFixedThreadPool(requests.size());
    List<Future<WaitlistResponse>> futures = new ArrayList<>();
    List<WaitlistResponse> responses = new ArrayList<>();
    try {
      for (RegisterRequest request : requests) {
        futures.add(
            executor.submit(
                () -> {
                  ready.countDown();
                  if (!start.await(TIMEOUT_SECONDS, TimeUnit.SECONDS)) {
                    throw new IllegalStateException("동시 요청 시작 대기 시간이 초과됐다");
                  }
                  return register(request, counts);
                }));
      }
      assertThat(ready.await(TIMEOUT_SECONDS, TimeUnit.SECONDS)).isTrue();

      transactionTemplate.executeWithoutResult(
          status -> {
            lockingWork.run();
            start.countDown();
            awaitLockWaits(requests.size());
          });

      for (Future<WaitlistResponse> future : futures) {
        WaitlistResponse response = future.get(TIMEOUT_SECONDS, TimeUnit.SECONDS);
        if (response != null) {
          responses.add(response);
        }
      }
    } finally {
      start.countDown();
      executor.shutdownNow();
      assertThat(executor.awaitTermination(TIMEOUT_SECONDS, TimeUnit.SECONDS)).isTrue();
    }
    return new Outcomes(counts, responses);
  }

  /** 업무 오류로 거절되면 null이다. */
  private WaitlistResponse register(RegisterRequest request, Map<String, Integer> counts) {
    try {
      WaitlistResponse response = waitlistService.register(request.userId(), request.slotId());
      counts.merge(REGISTERED, 1, Integer::sum);
      return response;
    } catch (BusinessException e) {
      counts.merge(e.getErrorCode().name(), 1, Integer::sum);
      return null;
    }
  }

  private void lockUser(Long userId) {
    jdbcTemplate.queryForObject("SELECT id FROM users WHERE id = ? FOR UPDATE", Long.class, userId);
  }

  private void lockSlot(Long slotId) {
    jdbcTemplate.queryForObject("SELECT id FROM slot WHERE id = ? FOR UPDATE", Long.class, slotId);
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

  /** 대기 행은 성공 응답과 1:1이고, 모두 WAITING이며, 대기마다 생성 이력이 1행씩 있는지 확인한다. */
  private void assertOnlyRegisteredWaitlists(Outcomes outcomes) {
    List<Long> registeredIds =
        outcomes.responses().stream().map(WaitlistResponse::waitlistId).toList();
    assertThat(outcomes.responses())
        .extracting(WaitlistResponse::status)
        .containsOnly(WaitlistStatus.WAITING);
    assertThat(jdbcTemplate.queryForList("SELECT id FROM waitlist", Long.class))
        .containsExactlyInAnyOrderElementsOf(registeredIds);
    assertThat(jdbcTemplate.queryForList("SELECT status FROM waitlist", String.class))
        .containsOnly("WAITING");
    assertThat(
            jdbcTemplate.queryForList(
                "SELECT target_id FROM status_history WHERE target_type = 'WAITLIST' "
                    + "AND from_status IS NULL AND to_status = 'WAITING'",
                Long.class))
        .containsExactlyInAnyOrderElementsOf(registeredIds);
  }

  /** docs/erd.md 정합성 검사 쿼리 ①~④. */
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
        .as("④ 이벤트 유실")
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
    String email = "wait-" + UUID.randomUUID() + "@example.com";
    jdbcTemplate.update(
        "INSERT INTO users (email, password_hash, name, terms_agreed_at) "
            + "VALUES (?, 'hash', '김민수', NOW(6))",
        email);
    return jdbcTemplate.queryForObject("SELECT id FROM users WHERE email = ?", Long.class, email);
  }

  /** 다른 사람이 정원 1자리를 예약한 슬롯. */
  private Long insertFullSlot(int daysLater) {
    Long slotId = insertSlot(daysLater, 0, 0);
    jdbcTemplate.update(
        "INSERT INTO reservation (reservation_no, user_id, slot_id, type, expires_at, status) "
            + "VALUES (?, ?, ?, 'NORMAL', NOW(6) + INTERVAL 10 MINUTE, 'CONFIRMED')",
        "FP-TEST-" + daysLater,
        insertUser(),
        slotId);
    return slotId;
  }

  /** daysLater일 뒤 10시에 시작하는 정원 1 슬롯. 슬롯 시각은 DB 시각 기준으로 만든다. */
  private Long insertSlot(int daysLater, int remaining, int pendingAssignment) {
    String startAt =
        "TIMESTAMP(CURDATE()) + INTERVAL %d DAY + INTERVAL 10 HOUR".formatted(daysLater);
    jdbcTemplate.update(
        "INSERT INTO slot (space_id, start_at, end_at, price, capacity, remaining, pending_assignment) "
            + "VALUES (?, %1$s, %1$s + INTERVAL 2 HOUR, 6000, 1, ?, ?)".formatted(startAt),
        spaceId,
        remaining,
        pendingAssignment);
    return jdbcTemplate.queryForObject("SELECT MAX(id) FROM slot", Long.class);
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

  private record RegisterRequest(Long userId, Long slotId) {}

  private record Outcomes(Map<String, Integer> counts, List<WaitlistResponse> responses) {}
}
