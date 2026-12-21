package com.fairplay.event;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.AdditionalAnswers.delegatesTo;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;

import com.fairplay.TestcontainersConfiguration;
import com.fairplay.event.payload.EventPayload;
import com.fairplay.event.payload.OfferExpiredPayload;
import com.fairplay.event.payload.ReservationCancelledPayload;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.net.ServerSocket;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.producer.ProducerConfig;
import org.apache.kafka.common.serialization.StringSerializer;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.dao.TransientDataAccessResourceException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.kafka.core.DefaultKafkaProducerFactory;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.kafka.KafkaContainer;

/** Poller가 커밋된 행을 읽어야 하므로 테스트 메서드에 @Transactional을 붙이지 않는다. */
@SpringBootTest
@Import(TestcontainersConfiguration.class)
class OutboxPollerIntegrationTest {

  private static final Long SLOT_ID = 508L;

  @Autowired OutboxPoller outboxPoller;
  @Autowired OutboxService outboxService;
  @Autowired OutboxRecorder outboxRecorder;
  @Autowired KafkaTemplate<String, String> kafkaTemplate;
  @Autowired KafkaContainer kafkaContainer;
  @Autowired TransactionTemplate transactionTemplate;
  @Autowired JdbcTemplate jdbcTemplate;
  @Autowired ObjectMapper objectMapper;

  @Value("${fairplay.kafka.topic}")
  String topic;

  @BeforeEach
  void cleanUp() {
    jdbcTemplate.update("DELETE FROM outbox");
  }

  @Test
  @DisplayName("PENDING이 있으면 docs/events.md 형식으로 발행하고 PUBLISHED와 발행 시각을 남긴다")
  void publishesPendingEvent() throws Exception {
    UUID eventId = record(new OfferExpiredPayload(9002L, 78L));
    LocalDateTime dbNowBefore = dbTime("SELECT NOW(6)");

    outboxPoller.publishPending();

    Map<String, Object> row = row(eventId);
    assertThat(row.get("status")).isEqualTo("PUBLISHED");
    assertThat(row.get("attempt_count")).isEqualTo(0);
    assertThat(dbTime("SELECT published_at FROM outbox"))
        .isBetween(dbNowBefore, dbTime("SELECT NOW(6)"));
    assertThat(dbTime("SELECT updated_at FROM outbox")).isAfterOrEqualTo(dbNowBefore);

    List<ConsumerRecord<String, String>> messages = messages(eventId);
    assertThat(messages).hasSize(1);
    assertThat(messages.get(0).key()).isEqualTo(SLOT_ID.toString());
    String occurredAt =
        dbTime("SELECT occurred_at FROM outbox")
                .format(DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss.SSS"))
            + "+09:00";
    JsonNode expected =
        objectMapper.readTree(
            """
            {
              "eventId": "%s",
              "eventType": "OfferExpired",
              "slotId": 508,
              "occurredAt": "%s",
              "payload": { "reservationId": 9002, "waitlistId": 78 }
            }
            """
                .formatted(eventId, occurredAt));
    assertThat(objectMapper.readTree(messages.get(0).value())).isEqualTo(expected);
  }

  @Test
  @DisplayName("앱이 뜨면 토픽이 파티션 3으로 만들어져 있다")
  void createsTopicWithThreePartitions() {
    assertThat(kafkaTemplate.partitionsFor(topic)).hasSize(3);
  }

  @Test
  @DisplayName("이미 PUBLISHED이면 다시 발행하지 않는다")
  void doesNotPublishTwice() throws Exception {
    UUID eventId = record(new ReservationCancelledPayload(9001L));

    outboxPoller.publishPending();
    outboxPoller.publishPending();

    assertThat(messages(eventId)).hasSize(1);
  }

  @Test
  @DisplayName("Kafka에 연결할 수 없으면 첫 건만 실패로 기록하고 멈추며, 연결되면 모두 발행한다")
  void keepsPendingOnFailureAndRecovers() throws Exception {
    UUID first = record(new ReservationCancelledPayload(9001L));
    UUID second = record(new ReservationCancelledPayload(9002L));
    LocalDateTime dbNowBefore = dbTime("SELECT NOW(6)");

    publishWithUnreachableKafka();

    Map<String, Object> failed = row(first);
    assertThat(failed.get("status")).isEqualTo("PENDING");
    assertThat(failed.get("attempt_count")).isEqualTo(1);
    assertThat((String) failed.get("last_error")).startsWith("TimeoutException: ");
    assertThat(failed.get("published_at")).isNull();
    assertThat(dbTime("SELECT updated_at FROM outbox ORDER BY id LIMIT 1"))
        .isAfterOrEqualTo(dbNowBefore);
    Map<String, Object> notSent = row(second);
    assertThat(notSent.get("status")).isEqualTo("PENDING");
    assertThat(notSent.get("attempt_count")).isEqualTo(0);
    assertThat(notSent.get("last_error")).isNull();

    outboxPoller.publishPending();

    // 실패했던 기록은 장애를 추적할 수 있게 남겨 둔다
    Map<String, Object> recovered = row(first);
    assertThat(recovered.get("status")).isEqualTo("PUBLISHED");
    assertThat(recovered.get("attempt_count")).isEqualTo(1);
    assertThat(recovered.get("last_error")).isEqualTo(failed.get("last_error"));
    assertThat(row(second).get("status")).isEqualTo("PUBLISHED");
    assertThat(messages(first)).hasSize(1);
    assertThat(messages(second)).hasSize(1);
  }

  @Test
  @DisplayName("ack를 받은 뒤 PUBLISHED 표시가 실패하면 실패로 세지 않고 같은 eventId로 다시 발행한다")
  void republishesWhenMarkingFails() throws Exception {
    UUID eventId = record(new ReservationCancelledPayload(9001L));
    OutboxService failingService = mock(OutboxService.class, delegatesTo(outboxService));
    doThrow(new TransientDataAccessResourceException("DB 연결 끊김"))
        .when(failingService)
        .markPublished(anyLong());
    OutboxPoller failingPoller =
        new OutboxPoller(failingService, kafkaTemplate, objectMapper, topic, 100);

    assertThatThrownBy(failingPoller::publishPending)
        .isInstanceOf(TransientDataAccessResourceException.class);

    assertThat(row(eventId).get("status")).isEqualTo("PENDING");
    assertThat(row(eventId).get("attempt_count")).isEqualTo(0);

    outboxPoller.publishPending();

    assertThat(row(eventId).get("status")).isEqualTo("PUBLISHED");
    assertThat(messages(eventId)).hasSize(2);
  }

  @Test
  @DisplayName("실패 이유가 500자를 넘으면 500자로 잘라 저장한다")
  void truncatesLastError() {
    UUID eventId = record(new ReservationCancelledPayload(9001L));
    Long id = jdbcTemplate.queryForObject("SELECT id FROM outbox", Long.class);

    outboxService.markFailed(id, "가".repeat(501));

    assertThat(row(eventId).get("last_error")).isEqualTo("가".repeat(500));
  }

  @Test
  @DisplayName("이미 PUBLISHED인 행이면 실패나 발행 완료를 다시 표시해도 바뀌지 않는다")
  void marksOnlyPendingRows() {
    UUID eventId = record(new ReservationCancelledPayload(9001L));
    Long id = jdbcTemplate.queryForObject("SELECT id FROM outbox", Long.class);
    outboxService.markPublished(id);
    Map<String, Object> published = row(eventId);

    outboxService.markFailed(id, "늦은 실패");
    outboxService.markPublished(id);

    assertThat(row(eventId)).isEqualTo(published);
  }

  private UUID record(EventPayload payload) {
    return transactionTemplate.execute(status -> outboxRecorder.record(SLOT_ID, payload));
  }

  /** 아무도 듣지 않는 포트로 보내 실제 연결 실패를 만든다. 대기 시간만 짧게 줄인다. */
  private void publishWithUnreachableKafka() throws Exception {
    int closedPort;
    try (ServerSocket socket = new ServerSocket(0)) {
      closedPort = socket.getLocalPort();
    }
    DefaultKafkaProducerFactory<String, String> producerFactory =
        new DefaultKafkaProducerFactory<>(
            Map.of(
                ProducerConfig.BOOTSTRAP_SERVERS_CONFIG,
                "localhost:" + closedPort,
                ProducerConfig.MAX_BLOCK_MS_CONFIG,
                500),
            new StringSerializer(),
            new StringSerializer());
    try {
      new OutboxPoller(
              outboxService, new KafkaTemplate<>(producerFactory), objectMapper, topic, 100)
          .publishPending();
    } finally {
      producerFactory.destroy();
    }
  }

  private List<ConsumerRecord<String, String>> messages(UUID eventId) throws Exception {
    return ReservationEventsReader.read(
        kafkaContainer.getBootstrapServers(), topic, eventId, objectMapper);
  }

  private Map<String, Object> row(UUID eventId) {
    return jdbcTemplate.queryForMap(
        "SELECT status, attempt_count, last_error, published_at FROM outbox WHERE event_id = ?",
        eventId.toString());
  }

  /** 드라이버의 시간대 변환을 거치지 않도록 문자열로 읽는다. */
  private LocalDateTime dbTime(String sql) {
    String value = jdbcTemplate.queryForObject("SELECT CAST((" + sql + ") AS CHAR)", String.class);
    return LocalDateTime.parse(value.replace(' ', 'T'));
  }
}
