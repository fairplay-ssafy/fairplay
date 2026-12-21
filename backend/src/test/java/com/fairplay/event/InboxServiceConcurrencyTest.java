package com.fairplay.event;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.fairplay.TestcontainersConfiguration;
import com.fairplay.event.domain.EventType;
import com.fairplay.event.payload.OfferExpiredPayload;
import com.fairplay.event.payload.ReservationCancelledPayload;
import java.sql.SQLException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.beans.factory.config.AutowireCapableBeanFactory;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.dao.CannotAcquireLockException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.MySQLContainer;

/**
 * 같은 이벤트를 동시에 처리하는 테스트. 리밸런스로 두 컨슈머가 같은 이벤트를 함께 처리하는 경우에 해당한다.
 *
 * <p>먼저 처리한 쪽을 처리기 안에서 멈춰 두고, 나머지가 inbox INSERT에서 DB 잠금을 기다리는 것을 확인한 뒤 커밋하거나 롤백시킨다. 그래서
 * 실제로 겹친 것이 보장된다.
 *
 * <p>호출마다 커넥션이 하나씩 필요하므로 동시 호출 수는 풀 크기(기본 10)보다 작게 둔다. 설정을 바꾸지 않아야 다른 통합 테스트와 컨테이너를 나눠
 * 쓴다.
 */
@SpringBootTest
@Import(TestcontainersConfiguration.class)
class InboxServiceConcurrencyTest {

  private static final Long SLOT_ID = 508L;
  private static final int CONCURRENT_CALLS = 8;
  private static final Duration TIMEOUT = Duration.ofSeconds(20);
  private static final int MYSQL_LOCK_WAIT_TIMEOUT = 1205;
  private static final int MYSQL_DEADLOCK = 1213;

  @Autowired InboxRecorder inboxRecorder;
  @Autowired OutboxRecorder outboxRecorder;
  @Autowired AutowireCapableBeanFactory beanFactory;
  @Autowired TransactionTemplate transactionTemplate;
  @Autowired JdbcTemplate jdbcTemplate;
  @Autowired MySQLContainer<?> mysqlContainer;

  @Value("${fairplay.kafka.consumer-group}")
  String consumerGroup;

  private final UUID eventId = UUID.randomUUID();
  private final RecordingEventHandler<ReservationCancelledPayload> handler =
      new RecordingEventHandler<>(
          EventType.ReservationCancelled, ReservationCancelledPayload.class);
  private final CountDownLatch firstHandling = new CountDownLatch(1);
  private final CountDownLatch finishFirst = new CountDownLatch(1);

  private ExecutorService executor;
  private InboxService inboxService;
  private JdbcTemplate rootJdbcTemplate;

  @BeforeEach
  void setUp() {
    clearTables();
    executor = Executors.newFixedThreadPool(CONCURRENT_CALLS);
    // 잠금 대기 조회(performance_schema)는 일반 사용자에게 권한이 없다. Testcontainers의 root 비밀번호는 일반 사용자와 같다.
    rootJdbcTemplate =
        new JdbcTemplate(
            new DriverManagerDataSource(
                mysqlContainer.getJdbcUrl(), "root", mysqlContainer.getPassword()));
    inboxService = transactionalInboxService();
  }

  @AfterEach
  void tearDown() throws Exception {
    // 실패한 테스트도 처리기를 풀어 주어 스레드와 DB 잠금을 남기지 않는다
    finishFirst.countDown();
    executor.shutdownNow();
    assertThat(executor.awaitTermination(TIMEOUT.toSeconds(), TimeUnit.SECONDS)).isTrue();
    clearTables();
  }

  @Test
  @DisplayName("같은 이벤트를 동시에 8번 처리하면 처리기는 한 번만 실행되고 나머지는 예외 없이 끝난다")
  void handlesOnceWhenProcessedConcurrently() throws Exception {
    writeAndPauseFirst(false);
    CountDownLatch ready = new CountDownLatch(CONCURRENT_CALLS);
    CountDownLatch start = new CountDownLatch(1);
    List<Future<Throwable>> calls = new ArrayList<>();
    for (int i = 0; i < CONCURRENT_CALLS; i++) {
      calls.add(
          executor.submit(
              () -> {
                ready.countDown();
                awaitLatch(start);
                return process();
              }));
    }
    awaitLatch(ready);
    start.countDown();

    awaitInboxLockWaits(CONCURRENT_CALLS - 1);
    finishFirst.countDown();

    assertThat(results(calls)).containsOnlyNulls();
    assertThat(handler.callCount(eventId)).isEqualTo(1);
    assertProcessedExactlyOnce();
  }

  @Test
  @DisplayName("먼저 처리한 쪽이 커밋되면 기다리던 두 번째는 중복으로 정상 종료한다")
  void waitingCallSkipsWhenFirstCommits() throws Exception {
    Future<Throwable> first = startFirst(false);
    Future<Throwable> second = executor.submit(this::process);
    awaitInboxLockWaits(1);
    assertThat(handler.callCount(eventId)).as("첫 처리가 끝나기 전 호출 수").isEqualTo(1);

    finishFirst.countDown();

    assertThat(result(first)).isNull();
    assertThat(result(second)).isNull();
    assertThat(handler.callCount(eventId)).isEqualTo(1);
    assertProcessedExactlyOnce();
  }

  @Test
  @DisplayName("먼저 처리한 쪽이 롤백되면 기다리던 두 번째가 처리해 한 번만 반영된다")
  void waitingCallHandlesWhenFirstRollsBack() throws Exception {
    Future<Throwable> first = startFirst(true);
    Future<Throwable> second = executor.submit(this::process);
    awaitInboxLockWaits(1);
    assertThat(handler.callCount(eventId)).as("첫 처리가 끝나기 전 호출 수").isEqualTo(1);

    finishFirst.countDown();

    assertThat(result(first)).isInstanceOf(FirstCallFailure.class);
    assertThat(result(second)).isNull();
    assertThat(handler.callCount(eventId)).isEqualTo(2);
    assertProcessedExactlyOnce();
  }

  /**
   * 롤백되는 순간 기다리던 호출들이 함께 공유 잠금을 얻고 서로의 INSERT를 막아 교착이 날 수 있다. InnoDB가 교착을 풀며 일부를 취소하므로
   * 정합성은 지켜지고, 취소된 호출은 다시 받으면 중복으로 끝난다.
   */
  @Test
  @DisplayName("여럿이 기다리다 첫 처리가 롤백되면 하나만 처리하고, 교착으로 취소된 호출은 재시도하면 중복으로 끝난다")
  void onlyOneOfManyWaitersHandlesWhenFirstRollsBack() throws Exception {
    Future<Throwable> first = startFirst(true);
    List<Future<Throwable>> waiters = new ArrayList<>();
    for (int i = 0; i < CONCURRENT_CALLS - 1; i++) {
      waiters.add(executor.submit(this::process));
    }
    awaitInboxLockWaits(waiters.size());

    finishFirst.countDown();

    assertThat(result(first)).isInstanceOf(FirstCallFailure.class);
    List<Throwable> failures = results(waiters).stream().filter(e -> e != null).toList();
    assertThat(failures)
        .hasSizeLessThan(waiters.size())
        .allSatisfy(failure -> assertLockFailure(failure, MYSQL_DEADLOCK));
    assertThat(handler.callCount(eventId)).as("롤백된 첫 호출과 성공한 호출").isEqualTo(2);
    assertProcessedExactlyOnce();

    for (int i = 0; i < failures.size(); i++) {
      assertThat(process()).as("교착으로 취소된 호출의 재시도").isNull();
    }
    assertThat(handler.callCount(eventId)).isEqualTo(2);
    assertProcessedExactlyOnce();
  }

  @Test
  @DisplayName("첫 처리가 길어져 두 번째의 잠금 대기 시간이 초과되면 두 번째만 실패하고, 재시도하면 중복으로 끝난다")
  void waitingCallFailsOnLockWaitTimeoutAndSkipsOnRetry() throws Exception {
    Future<Throwable> first = startFirst(false);

    Future<Throwable> second = executor.submit(this::processWithShortLockWait);

    assertLockFailure(result(second), MYSQL_LOCK_WAIT_TIMEOUT);
    assertThat(first.isDone()).as("첫 처리가 끝났는지").isFalse();
    finishFirst.countDown();
    assertThat(result(first)).isNull();
    assertThat(process()).as("잠금 대기 시간이 초과된 호출의 재시도").isNull();
    assertThat(handler.callCount(eventId)).isEqualTo(1);
    assertProcessedExactlyOnce();
  }

  /**
   * 테스트용 처리기를 쓰는 InboxService. 빈을 바꿔 끼우면 컨텍스트와 컨테이너가 하나씩 더 생기므로, 직접 만들고 실제 빈과 같은 후처리로
   * {@code @Transactional} 프록시만 입힌다.
   */
  private InboxService transactionalInboxService() {
    ReservationEventHandlers handlers =
        new ReservationEventHandlers(
            List.of(
                handler,
                new RecordingEventHandler<>(EventType.OfferExpired, OfferExpiredPayload.class)));
    return (InboxService)
        beanFactory.initializeBean(
            new InboxService(inboxRecorder, handlers, consumerGroup), "recordingInboxService");
  }

  /** 처리기가 outbox에 1행을 쓴다. 첫 호출은 쓴 뒤 finishFirst까지 멈췄다가 끝나거나 예외를 던진다. */
  private void writeAndPauseFirst(boolean failFirst) {
    handler.on(
        eventId,
        call -> {
          outboxRecorder.record(SLOT_ID, new OfferExpiredPayload(9002L, 78L));
          if (call == 1) {
            firstHandling.countDown();
            awaitLatch(finishFirst);
            if (failFirst) {
              throw new FirstCallFailure();
            }
          }
        });
  }

  /** 첫 호출이 inbox INSERT를 마치고 커밋하지 않은 채 멈춘 상태로 만든다. */
  private Future<Throwable> startFirst(boolean fail) {
    writeAndPauseFirst(fail);
    Future<Throwable> first = executor.submit(this::process);
    awaitLatch(firstHandling);
    return first;
  }

  /** 정상으로 끝나면 null, 아니면 던진 예외를 돌려준다. */
  private Throwable process() {
    try {
      inboxService.process(
          new ReceivedEvent(eventId, SLOT_ID, new ReservationCancelledPayload(9001L)));
      return null;
    } catch (RuntimeException e) {
      return e;
    }
  }

  /** 잠금 대기 한도를 기본 50초에서 1초로 줄여 호출한다. 커넥션을 풀에 돌려주기 전에 되돌린다. */
  private Throwable processWithShortLockWait() {
    return transactionTemplate.execute(
        status -> {
          jdbcTemplate.execute("SET SESSION innodb_lock_wait_timeout = 1");
          try {
            return process();
          } finally {
            jdbcTemplate.execute("SET SESSION innodb_lock_wait_timeout = DEFAULT");
            status.setRollbackOnly();
          }
        });
  }

  /** inbox INSERT에서 잠금을 기다리는 트랜잭션이 expected개가 될 때까지 다시 조회한다. */
  private void awaitInboxLockWaits(int expected) {
    await()
        .atMost(TIMEOUT)
        .untilAsserted(
            () ->
                assertThat(countInboxLockWaits()).as("inbox 잠금을 기다리는 트랜잭션 수").isEqualTo(expected));
  }

  private int countInboxLockWaits() {
    return rootJdbcTemplate.queryForObject(
        """
        SELECT COUNT(DISTINCT w.requesting_engine_transaction_id)
        FROM performance_schema.data_lock_waits w
        JOIN performance_schema.data_locks l ON l.engine_lock_id = w.requesting_engine_lock_id
        WHERE l.object_name = 'inbox' AND l.index_name = 'uk_inbox_event'
        """,
        Integer.class);
  }

  private void assertProcessedExactlyOnce() {
    assertThat(jdbcTemplate.queryForObject("SELECT COUNT(*) FROM outbox", Integer.class))
        .as("처리기가 쓴 행")
        .isEqualTo(1);
    assertThat(
            jdbcTemplate.queryForList(
                "SELECT event_id FROM inbox WHERE consumer_group = ?", String.class, consumerGroup))
        .containsExactly(eventId.toString());
  }

  private static void assertLockFailure(Throwable failure, int mysqlErrorCode) {
    assertThat(failure)
        .isInstanceOf(CannotAcquireLockException.class)
        .rootCause()
        .isInstanceOfSatisfying(
            SQLException.class, e -> assertThat(e.getErrorCode()).isEqualTo(mysqlErrorCode));
  }

  private static Throwable result(Future<Throwable> call) throws Exception {
    return call.get(TIMEOUT.toSeconds(), TimeUnit.SECONDS);
  }

  private static List<Throwable> results(List<Future<Throwable>> calls) throws Exception {
    List<Throwable> results = new ArrayList<>();
    for (Future<Throwable> call : calls) {
      results.add(result(call));
    }
    return results;
  }

  private static void awaitLatch(CountDownLatch latch) {
    try {
      if (!latch.await(TIMEOUT.toSeconds() * 2, TimeUnit.SECONDS)) {
        throw new IllegalStateException("동시 처리 순서를 맞추는 대기 시간이 초과됐다");
      }
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new IllegalStateException("동시 처리 순서를 맞추는 대기가 중단됐다", e);
    }
  }

  private void clearTables() {
    jdbcTemplate.update("DELETE FROM outbox");
    jdbcTemplate.update("DELETE FROM inbox");
  }

  private static class FirstCallFailure extends RuntimeException {}
}
