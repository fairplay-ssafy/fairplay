package com.fairplay.event;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fairplay.TestcontainersConfiguration;
import com.fairplay.event.domain.OutboxEvent;
import com.fairplay.event.payload.EventPayload;
import com.fairplay.event.payload.OfferExpiredPayload;
import com.fairplay.event.payload.ReservationCancelledPayload;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.LocalDateTime;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.IllegalTransactionStateException;
import org.springframework.transaction.support.TransactionTemplate;

/** 트랜잭션 경계(커밋·롤백·MANDATORY)를 확인하므로 테스트 메서드에 @Transactional을 붙이지 않는다. */
@SpringBootTest
@Import(TestcontainersConfiguration.class)
class OutboxRecorderIntegrationTest {

  private static final Long SLOT_ID = 508L;

  @Autowired OutboxRecorder outboxRecorder;
  @Autowired OutboxRepository outboxRepository;
  @Autowired TransactionTemplate transactionTemplate;
  @Autowired JdbcTemplate jdbcTemplate;
  @Autowired ObjectMapper objectMapper;

  @BeforeEach
  void cleanUp() {
    jdbcTemplate.update("DELETE FROM outbox");
  }

  @Test
  @DisplayName("트랜잭션이 커밋되면 PENDING 1행이 남고 돌려준 eventId와 같다")
  void recordsOnePendingRowOnCommit() {
    UUID eventId = record(new ReservationCancelledPayload(9001L));

    Map<String, Object> row = jdbcTemplate.queryForMap("SELECT * FROM outbox");
    assertThat(row.get("event_id")).isEqualTo(eventId.toString());
    assertThat(((Number) row.get("slot_id")).longValue()).isEqualTo(SLOT_ID);
    assertThat(row.get("status")).isEqualTo("PENDING");
    assertThat(row.get("published_at")).isNull();
    assertThat(((Number) row.get("attempt_count")).intValue()).isZero();
    assertThat(row.get("last_error")).isNull();
  }

  @Test
  @DisplayName("같은 트랜잭션이 예외로 롤백되면 이벤트도 남지 않는다")
  void rollsBackWithCallerTransaction() {
    assertThatThrownBy(
            () ->
                transactionTemplate.executeWithoutResult(
                    status -> {
                      outboxRecorder.record(SLOT_ID, new ReservationCancelledPayload(9001L));
                      // INSERT가 DB로 나갔는지 같은 커넥션으로 확인한 뒤 롤백시킨다
                      assertThat(countRows()).isEqualTo(1);
                      throw new IllegalStateException("상태 변경 실패");
                    }))
        .isInstanceOf(IllegalStateException.class)
        .hasMessage("상태 변경 실패");

    assertThat(countRows()).isZero();
  }

  @Test
  @DisplayName("트랜잭션 없이 호출하면 IllegalTransactionStateException이 나고 이벤트가 남지 않는다")
  void failsWithoutTransaction() {
    assertThatThrownBy(() -> outboxRecorder.record(SLOT_ID, new ReservationCancelledPayload(9001L)))
        .isInstanceOf(IllegalTransactionStateException.class);

    assertThat(countRows()).isZero();
  }

  @Test
  @DisplayName("이벤트 타입마다 docs/events.md의 필드만 담은 payload가 저장된다")
  void storesPayloadPerEventType() throws Exception {
    assertStored(
        new ReservationCancelledPayload(9001L),
        "ReservationCancelled",
        "{\"reservationId\": 9001}");
    assertStored(
        new OfferExpiredPayload(9002L, 78L),
        "OfferExpired",
        "{\"reservationId\": 9002, \"waitlistId\": 78}");
  }

  @Test
  @DisplayName("occurred_at은 마이크로초까지 DB 시각이고 엔티티로 읽어도 시간대가 바뀌지 않는다")
  void usesDatabaseTimeForOccurredAt() {
    LocalDateTime dbNowBefore = dbTime("SELECT NOW(6)");

    record(new ReservationCancelledPayload(9001L));

    // 초나 밀리초로 잘리면 앞 시각보다 이르게 되어 실패한다
    LocalDateTime dbNowAfter = dbTime("SELECT NOW(6)");
    LocalDateTime occurredAt = dbTime("SELECT occurred_at FROM outbox");
    assertThat(occurredAt).isBetween(dbNowBefore, dbNowAfter);
    OutboxEvent event = outboxRepository.findAll().get(0);
    assertThat(event.getOccurredAt()).isEqualTo(occurredAt);
  }

  private UUID record(EventPayload payload) {
    return transactionTemplate.execute(status -> outboxRecorder.record(SLOT_ID, payload));
  }

  private void assertStored(EventPayload payload, String eventType, String json) throws Exception {
    UUID eventId = record(payload);

    Map<String, Object> row =
        jdbcTemplate.queryForMap(
            "SELECT event_type, CAST(payload AS CHAR) AS payload, JSON_TYPE(payload) AS json_type "
                + "FROM outbox WHERE event_id = ?",
            eventId.toString());
    assertThat(row.get("event_type")).isEqualTo(eventType);
    assertThat(row.get("json_type")).isEqualTo("OBJECT");
    // MySQL이 JSON 키 순서를 바꿀 수 있어 문자열이 아니라 내용으로 비교한다
    assertThat(objectMapper.readTree((String) row.get("payload")))
        .isEqualTo(objectMapper.readTree(json));
  }

  private int countRows() {
    return jdbcTemplate.queryForObject("SELECT COUNT(*) FROM outbox", Integer.class);
  }

  /** 드라이버의 시간대 변환을 거치지 않도록 문자열로 읽는다. */
  private LocalDateTime dbTime(String sql) {
    String value = jdbcTemplate.queryForObject("SELECT CAST((" + sql + ") AS CHAR)", String.class);
    return LocalDateTime.parse(value.replace(' ', 'T'));
  }
}
