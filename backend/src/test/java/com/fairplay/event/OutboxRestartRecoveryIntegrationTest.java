package com.fairplay.event;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.fairplay.TestcontainersConfiguration;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Duration;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.annotation.DirtiesContext;
import org.testcontainers.kafka.KafkaContainer;

/**
 * 이벤트를 저장하고 발행하기 전에 앱이 죽은 상황(F4). 스케줄이 시작되기 전에 이미 PENDING이 있으면, 앱이 뜬 뒤 스케줄만으로 발행되는지
 * 확인한다.
 *
 * <p>스케줄이 계속 도는 컨텍스트라 다른 테스트와 나눠 쓰지 않고 끝나면 닫는다.
 */
@SpringBootTest(properties = "fairplay.scheduling.enabled=true")
@Import({
  TestcontainersConfiguration.class,
  OutboxRestartRecoveryIntegrationTest.LeftoverEventConfig.class
})
@DirtiesContext
class OutboxRestartRecoveryIntegrationTest {

  private static final UUID EVENT_ID = UUID.randomUUID();

  @TestConfiguration(proxyBeanMethods = false)
  static class LeftoverEventConfig {

    /** 모든 빈이 만들어진 뒤, 스케줄이 시작되는 ContextRefreshedEvent보다 먼저 실행된다. */
    @Bean
    SmartInitializingSingleton leftoverEvent(JdbcTemplate jdbcTemplate) {
      return () ->
          jdbcTemplate.update(
              "INSERT INTO outbox (event_id, event_type, slot_id, payload, occurred_at) "
                  + "VALUES (?, 'ReservationCancelled', 508, '{\"reservationId\": 9001}', "
                  + "NOW(6) - INTERVAL 1 MINUTE)",
              EVENT_ID.toString());
    }
  }

  @Autowired KafkaContainer kafkaContainer;
  @Autowired JdbcTemplate jdbcTemplate;
  @Autowired ObjectMapper objectMapper;

  @Value("${fairplay.kafka.topic}")
  String topic;

  @Test
  @DisplayName("앱이 뜨기 전에 남은 PENDING이 있으면 스케줄이 발행한다")
  void publishesLeftoverEventAfterRestart() throws Exception {
    await()
        .atMost(Duration.ofSeconds(20))
        .untilAsserted(
            () ->
                assertThat(
                        jdbcTemplate.queryForObject(
                            "SELECT status FROM outbox WHERE event_id = ?",
                            String.class,
                            EVENT_ID.toString()))
                    .isEqualTo("PUBLISHED"));

    assertThat(
            ReservationEventsReader.read(
                kafkaContainer.getBootstrapServers(), topic, EVENT_ID, objectMapper))
        .hasSize(1);
  }
}
