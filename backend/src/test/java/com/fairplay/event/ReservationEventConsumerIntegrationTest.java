package com.fairplay.event;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.junit.jupiter.params.provider.Arguments.argumentSet;

import com.fairplay.TestcontainersConfiguration;
import com.fairplay.event.domain.EventType;
import com.fairplay.event.payload.OfferExpiredPayload;
import com.fairplay.event.payload.ReservationCancelledPayload;
import com.fasterxml.jackson.core.JsonParseException;
import java.io.IOException;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.kafka.config.KafkaListenerEndpointRegistry;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.listener.ConcurrentMessageListenerContainer;
import org.springframework.test.annotation.DirtiesContext;

/**
 * 실제 Kafka로 받은 이벤트가 정확히 한 번 처리되는지 확인한다.
 *
 * <p>같은 키로 보낸 이벤트는 순서대로 처리되므로, 마지막에 보낸 이벤트가 처리되면 앞의 이벤트도 모두 끝난 것이다. 그래서 시간으로 기다리지 않는다.
 *
 * <p>리스너가 계속 도는 컨텍스트라 다른 테스트와 나눠 쓰지 않고 끝나면 닫는다.
 */
@SpringBootTest(properties = "spring.kafka.listener.auto-startup=true")
@Import({
  TestcontainersConfiguration.class,
  ReservationEventConsumerIntegrationTest.RecordingHandlersConfig.class
})
@DirtiesContext
@ExtendWith(OutputCaptureExtension.class)
class ReservationEventConsumerIntegrationTest {

  private static final Long SLOT_ID = 508L;
  private static final Duration TIMEOUT = Duration.ofSeconds(20);

  private static final String STOPPED_LOG = "kafka consumer stopped abnormally";
  private static final String SKIPPED_LOG = "unreadable event skipped";

  /** 처리기에서 난 OutOfMemoryError 같은 JVM 수준의 Error를 대신한다. */
  private static class SimulatedError extends Error {}

  private static final RecordingEventHandler<ReservationCancelledPayload> CANCELLED =
      new RecordingEventHandler<>(
          EventType.ReservationCancelled, ReservationCancelledPayload.class);
  private static final RecordingEventHandler<OfferExpiredPayload> EXPIRED =
      new RecordingEventHandler<>(EventType.OfferExpired, OfferExpiredPayload.class);

  /** 실제 처리기가 무엇이든 영향받지 않게 등록소째로 바꾼다. */
  @TestConfiguration(proxyBeanMethods = false)
  static class RecordingHandlersConfig {

    @Bean
    @Primary
    ReservationEventHandlers recordingHandlers() {
      return new ReservationEventHandlers(List.of(CANCELLED, EXPIRED));
    }
  }

  @Autowired OutboxPoller outboxPoller;
  @Autowired OutboxRecorder outboxRecorder;
  @Autowired KafkaTemplate<String, String> kafkaTemplate;
  @Autowired JdbcTemplate jdbcTemplate;
  @Autowired KafkaListenerEndpointRegistry listenerRegistry;

  @Value("${fairplay.kafka.topic}")
  String topic;

  /**
   * 컨슈머 스레드 3개가 파티션을 1개씩 나눠 맡을 때까지 기다린다. 시작 직후의 리밸런스가 재시도 도중에 일어나면 시도 횟수가 1부터 다시 세어져,
   * 횟수 제한이 생겨도 재시도 테스트가 잡지 못한다.
   */
  @BeforeEach
  void awaitStableAssignment() {
    await()
        .atMost(TIMEOUT)
        .until(
            () ->
                listenerContainer().getContainers().stream()
                    .map(child -> child.getAssignedPartitions().size())
                    .toList()
                    .equals(List.of(1, 1, 1)));
  }

  @BeforeEach
  @AfterEach
  void cleanUp() {
    jdbcTemplate.update("DELETE FROM outbox");
    jdbcTemplate.update("DELETE FROM inbox");
    CANCELLED.reset();
    EXPIRED.reset();
  }

  @Test
  @DisplayName("같은 eventId를 두 번 받으면 처리기를 한 번만 부르고 inbox에 1행만 남긴다")
  void handlesDuplicateEventOnce() throws Exception {
    UUID duplicated = UUID.randomUUID();
    UUID last = UUID.randomUUID();

    send(cancelled(duplicated));
    send(cancelled(duplicated));
    send(cancelled(last));

    awaitProcessed(last);
    assertThat(CANCELLED.calls()).containsExactly(duplicated, last);
    assertThat(inboxCount(duplicated)).isEqualTo(1);
    Map<String, Object> row =
        jdbcTemplate.queryForMap(
            "SELECT consumer_group, event_type, status FROM inbox WHERE event_id = ?",
            duplicated.toString());
    assertThat(row)
        .containsEntry("consumer_group", "succession")
        .containsEntry("event_type", "ReservationCancelled")
        .containsEntry("status", "PROCESSED");
  }

  @Test
  @DisplayName("처리기가 DB에 쓴 뒤 예외를 던지면 inbox까지 롤백되고 다시 받아 한 번만 반영한다")
  void rollsBackInboxAndHandlerTogether() throws Exception {
    UUID eventId = UUID.randomUUID();
    CANCELLED.on(
        eventId,
        call -> {
          outboxRecorder.record(SLOT_ID, new OfferExpiredPayload(9002L, 78L));
          if (call == 1) {
            throw new IllegalStateException("첫 처리 실패");
          }
        });

    send(cancelled(eventId));

    awaitProcessed(eventId);
    assertThat(CANCELLED.callCount(eventId)).isEqualTo(2);
    assertThat(inboxCount(eventId)).isEqualTo(1);
    assertThat(count("SELECT COUNT(*) FROM outbox")).isEqualTo(1);
  }

  /**
   * Spring 기본 설정이면 일반 예외는 10번, ClassCastException은 1번만 시도하고 건너뛴다. checked 예외는 {@code @Transactional}
   * 기본 설정이면 inbox가 커밋돼, 다시 받아도 중복으로 끝난다.
   */
  static Stream<Arguments> handlerFailures() {
    return Stream.of(
        argumentSet("일반 예외 12번", 12, new IllegalStateException("DB 연결 끊김")),
        argumentSet("Spring이 재시도하지 않는 예외", 1, new ClassCastException("처리기 버그")),
        argumentSet(
            "읽을 수 없는 메시지처럼 보이는 예외",
            1,
            new IllegalArgumentException(new JsonParseException(null, "처리기 안의 JSON 오류"))),
        argumentSet("checked 예외", 1, new IOException("처리기에서 새어 나온 checked 예외")));
  }

  @ParameterizedTest
  @MethodSource("handlerFailures")
  @DisplayName("처리기가 어떤 예외로 몇 번 실패해도 건너뛰지 않고, 뒤 이벤트는 성공한 다음에 처리한다")
  void retriesUntilSuccessInOrder(int failures, Exception failure) throws Exception {
    UUID failing = UUID.randomUUID();
    UUID next = UUID.randomUUID();
    CANCELLED.on(
        failing,
        call -> {
          if (call <= failures) {
            ReservationEventConsumerIntegrationTest.<RuntimeException>sneakyThrow(failure);
          }
        });

    send(cancelled(failing));
    send(cancelled(next));

    awaitProcessed(next);
    assertThat(CANCELLED.callCount(failing)).isEqualTo(failures + 1);
    assertThat(CANCELLED.calls()).hasSize(failures + 2).endsWith(failing, next);
    assertThat(inboxCount(failing)).isEqualTo(1);
  }

  @Test
  @DisplayName("처리기가 Error를 던지면 재시도 없이 컨슈머가 멈추고 ERROR 로그를 남기며, 다시 켜면 같은 이벤트를 처리한다")
  void stopsConsumerOnError(CapturedOutput output) throws Exception {
    UUID eventId = UUID.randomUUID();
    CANCELLED.on(
        eventId,
        call -> {
          throw new SimulatedError();
        });

    try {
      send(cancelled(eventId));

      awaitStopped();
      assertThat(CANCELLED.callCount(eventId)).isEqualTo(1);
      assertThat(inboxCount(eventId)).isZero();
      // 컨슈머 3개가 모두 멈추지만 로그는 원인이 된 컨슈머만 남긴다
      assertThat(output.getAll().lines().filter(line -> line.contains(STOPPED_LOG)))
          .singleElement()
          .asString()
          .contains(" ERROR ", "group=succession", "reason=ERROR");
    } finally {
      // 실패해도 리스너를 켜고 이 이벤트를 비워, 다음 테스트에 멈춘 리스너나 남은 이벤트를 넘기지 않는다
      CANCELLED.on(eventId, call -> {});
      listenerContainer().stop();
      listenerContainer().start();
      awaitProcessed(eventId);
    }
    assertThat(CANCELLED.callCount(eventId)).isEqualTo(2);
  }

  @Test
  @DisplayName("리스너를 정상 종료하면 비정상 종료 로그를 남기지 않는다")
  void logsNothingOnNormalStop(CapturedOutput output) {
    try {
      listenerContainer().stop();

      awaitStopped();
      assertThat(output.getAll()).doesNotContain(STOPPED_LOG);
    } finally {
      listenerContainer().start();
    }
  }

  static Stream<Arguments> unreadableMessages() {
    String eventId = UUID.randomUUID().toString();
    return Stream.of(
        argumentSet("깨진 JSON", "{ \"eventId\": "),
        argumentSet("값이 null", new Object[] {null}),
        argumentSet(
            "eventId 없음",
            "{\"eventType\":\"ReservationCancelled\",\"slotId\":508,\"payload\":{\"reservationId\":9001}}"),
        argumentSet(
            "slotId 없음",
            "{\"eventId\":\"%s\",\"eventType\":\"ReservationCancelled\",\"payload\":{\"reservationId\":9001}}"
                .formatted(eventId)),
        argumentSet(
            "payload id 없음",
            "{\"eventId\":\"%s\",\"eventType\":\"ReservationCancelled\",\"slotId\":508,\"payload\":{}}"
                .formatted(eventId)),
        argumentSet(
            "모르는 타입",
            "{\"eventId\":\"%s\",\"eventType\":\"WaitlistExhausted\",\"slotId\":508,\"payload\":{\"reservationId\":9001}}"
                .formatted(eventId)));
  }

  @ParameterizedTest
  @MethodSource("unreadableMessages")
  @DisplayName("읽을 수 없는 메시지면 ERROR 로그를 남기고 건너뛰어 다음 정상 이벤트를 처리한다")
  void skipsUnreadableMessage(String unreadable, CapturedOutput output) throws Exception {
    UUID next = UUID.randomUUID();

    send(unreadable);
    send(cancelled(next));

    awaitProcessed(next);
    assertThat(CANCELLED.calls()).containsExactly(next);
    assertThat(count("SELECT COUNT(*) FROM inbox")).isEqualTo(1);
    assertThat(output.getAll().lines().filter(line -> line.contains(SKIPPED_LOG)))
        .singleElement()
        .asString()
        .contains(" ERROR ", "partition=", "offset=");
  }

  @Test
  @DisplayName("outbox에 남은 이벤트를 발행하면 처리까지 끝나 정합성 검사 쿼리 ④가 0행이 된다")
  void processesPublishedOutboxEvent() {
    UUID eventId = UUID.randomUUID();
    // 검사 쿼리는 1분 넘게 지난 이벤트만 보므로 2분 전에 저장된 것으로 만든다
    jdbcTemplate.update(
        "INSERT INTO outbox (event_id, event_type, slot_id, payload, occurred_at, created_at) "
            + "VALUES (?, 'OfferExpired', ?, '{\"reservationId\": 9002, \"waitlistId\": 78}', "
            + "NOW(6) - INTERVAL 2 MINUTE, NOW(6) - INTERVAL 2 MINUTE)",
        eventId.toString(),
        SLOT_ID);
    assertThat(unprocessedEvents()).containsExactly(eventId.toString());

    outboxPoller.publishPending();

    awaitProcessed(eventId);
    assertThat(EXPIRED.calls()).containsExactly(eventId);
    assertThat(EXPIRED.payload(eventId)).isEqualTo(new OfferExpiredPayload(9002L, 78L));
    assertThat(unprocessedEvents()).isEmpty();
  }

  /** handle()에 선언하지 않은 checked 예외를 {@code @SneakyThrows}처럼 그대로 던진다. */
  @SuppressWarnings("unchecked")
  private static <E extends Throwable> void sneakyThrow(Throwable failure) throws E {
    throw (E) failure;
  }

  private ConcurrentMessageListenerContainer<?, ?> listenerContainer() {
    return (ConcurrentMessageListenerContainer<?, ?>)
        listenerRegistry.getListenerContainers().iterator().next();
  }

  private void send(String value) throws Exception {
    kafkaTemplate.send(topic, SLOT_ID.toString(), value).get(10, TimeUnit.SECONDS);
  }

  private static String cancelled(UUID eventId) {
    return """
        {
          "eventId": "%s",
          "eventType": "ReservationCancelled",
          "slotId": 508,
          "occurredAt": "2026-12-05T18:16:30.120+09:00",
          "payload": { "reservationId": 9001 }
        }
        """
        .formatted(eventId);
  }

  /** 컨테이너는 컨슈머가 모두 종료 이벤트를 낸 다음에 목록을 비운다. 그래서 비었으면 종료 로그도 이미 남은 것이다. */
  private void awaitStopped() {
    await().atMost(TIMEOUT).until(() -> listenerContainer().getContainers().isEmpty());
  }

  /** inbox 행이 보이면 처리 트랜잭션이 커밋된 것이다. */
  private void awaitProcessed(UUID eventId) {
    await().atMost(TIMEOUT).until(() -> inboxCount(eventId) == 1);
  }

  private int inboxCount(UUID eventId) {
    return count("SELECT COUNT(*) FROM inbox WHERE event_id = ?", eventId.toString());
  }

  private int count(String sql, Object... args) {
    return jdbcTemplate.queryForObject(sql, Integer.class, args);
  }

  /** docs/erd.md 정합성 검사 쿼리 ④: 발행한 이벤트가 1분 넘게 처리되지 않은 것. */
  private List<String> unprocessedEvents() {
    return jdbcTemplate.queryForList(
        "SELECT o.event_id FROM outbox o LEFT JOIN inbox i ON i.event_id = o.event_id "
            + "WHERE i.id IS NULL AND o.created_at < NOW(6) - INTERVAL 1 MINUTE",
        String.class);
  }
}
