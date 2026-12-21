package com.fairplay.event;

import com.fairplay.event.domain.OutboxEvent;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.NestedExceptionUtils;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * outbox의 PENDING 이벤트를 id순으로 Kafka에 최소 1회 발행한다. {@code KafkaTemplate}은 이 클래스에서만 쓴다.
 *
 * <ul>
 *   <li>한 건씩 보내고 브로커 ack를 받은 뒤 다음 건을 보낸다. 실패하면 뒤 이벤트를 보내지 않고 이번 주기를 끝낸다. 그래서 같은 슬롯의
 *       이벤트가 순서를 바꿔 나가지 않는다.
 *   <li>Kafka를 기다리는 동안 DB 트랜잭션을 열어 두지 않는다. 그래서 이 클래스에는 {@code @Transactional}을 붙이지 않는다.
 *   <li>ack를 받고 PUBLISHED로 바꾸기 전에 앱이 죽거나 DB 오류가 나면 같은 eventId로 다시 나간다. 중복은 Consumer의 Inbox가 막는다.
 * </ul>
 */
@Slf4j
@Component
public class OutboxPoller {

  /**
   * ack를 기다리는 상한. 보통은 프로듀서의 delivery.timeout.ms(10초)가 먼저 실패를 알려 주고, 이 값은 그 응답조차 없을 때 스케줄 스레드가
   * 멈춰 있지 않게 하는 안전장치다. 그래서 delivery.timeout.ms보다 길어야 한다.
   */
  static final Duration ACK_TIMEOUT = Duration.ofSeconds(15);

  private final OutboxService outboxService;
  private final KafkaTemplate<String, String> kafkaTemplate;
  private final ObjectMapper objectMapper;
  private final String topic;
  private final int batchSize;

  OutboxPoller(
      OutboxService outboxService,
      KafkaTemplate<String, String> kafkaTemplate,
      ObjectMapper objectMapper,
      @Value("${fairplay.kafka.topic}") String topic,
      @Value("${fairplay.outbox.batch-size}") int batchSize) {
    this.outboxService = outboxService;
    this.kafkaTemplate = kafkaTemplate;
    this.objectMapper = objectMapper;
    this.topic = topic;
    this.batchSize = batchSize;
  }

  /** 앞 주기가 끝나고 poll-interval 뒤에 다시 실행한다. 한 앱 안에서는 겹쳐 실행되지 않는다. */
  @Scheduled(fixedDelayString = "${fairplay.outbox.poll-interval}")
  public void publishPending() {
    List<OutboxEvent> events = outboxService.findPending(batchSize);
    for (OutboxEvent event : events) {
      if (!publish(event)) {
        return;
      }
      // publish의 catch 밖에서 부른다. 여기서 난 DB 오류는 발행 실패가 아니므로 attempt_count를 올리지 않는다.
      outboxService.markPublished(event.getId());
    }
  }

  /** ack를 받았으면 true. false면 이번 주기를 끝내야 한다. */
  private boolean publish(OutboxEvent event) {
    try {
      // send()가 바로 던지는 예외(메타데이터 조회 실패 등)와 전송 뒤 future로 오는 실패를 한곳에서 잡는다.
      kafkaTemplate
          .send(topic, String.valueOf(event.getSlotId()), toMessage(event))
          .get(ACK_TIMEOUT.toMillis(), TimeUnit.MILLISECONDS);
      return true;
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      logInterrupted(event);
      return false;
    } catch (ExecutionException | TimeoutException | JsonProcessingException | RuntimeException e) {
      // send() 안에서 인터럽트되면 Kafka가 인터럽트 상태를 되살리고 RuntimeException으로 감싸 던진다.
      if (Thread.currentThread().isInterrupted()) {
        logInterrupted(event);
        return false;
      }
      recordFailure(event, e);
      return false;
    }
  }

  private String toMessage(OutboxEvent event) throws JsonProcessingException {
    return objectMapper.writeValueAsString(
        EventMessage.of(event, objectMapper.readTree(event.getPayload())));
  }

  private void recordFailure(OutboxEvent event, Exception e) {
    Throwable cause = NestedExceptionUtils.getMostSpecificCause(e);
    String error = cause.getClass().getSimpleName() + ": " + cause.getMessage();
    log.warn(
        "outbox publish failed outboxId={} eventId={} attemptCount={} error={}",
        event.getId(),
        event.getEventId(),
        event.getAttemptCount() + 1,
        error);
    outboxService.markFailed(event.getId(), error);
  }

  /** 앱이 종료되는 중이다. 발행 실패가 아니므로 기록하지 않고 PENDING으로 남겨 재시작 뒤 다시 발행한다. */
  private static void logInterrupted(OutboxEvent event) {
    log.info(
        "outbox publish interrupted outboxId={} eventId={}", event.getId(), event.getEventId());
  }
}
