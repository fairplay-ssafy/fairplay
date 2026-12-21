package com.fairplay.global.config;

import java.time.Duration;
import java.util.Map;
import lombok.extern.slf4j.Slf4j;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.event.EventListener;
import org.springframework.core.NestedExceptionUtils;
import org.springframework.kafka.KafkaException;
import org.springframework.kafka.event.ConsumerStoppedEvent;
import org.springframework.kafka.listener.DefaultErrorHandler;
import org.springframework.kafka.listener.MessageListenerContainer;
import org.springframework.util.backoff.ExponentialBackOff;

/**
 * Consumer 처리 중 난 Exception을 성공할 때까지 재시도한다. 이벤트를 건너뛰면 취소된 자리가 아무에게도 배정되지 않기 때문이다.
 *
 * <p>대신 계속 실패하는 이벤트가 있으면 그 파티션의 뒤 이벤트가 모두 기다린다. 경고 로그의 attempt로 드러난다.
 *
 * <p>OutOfMemoryError 같은 Error는 재시도하지 않는다. 메시지 처리 실패가 아니라 JVM 장애라서 Spring Kafka가 컨슈머를 멈추게 두고 ERROR
 * 로그로 알린다. 오프셋을 커밋하지 않았으므로 다시 시작하면 그 이벤트부터 받는다.
 */
@Slf4j
@Configuration
public class KafkaConsumerConfig {

  private static final double RETRY_MULTIPLIER = 2.0;

  /** Spring Boot가 {@code @KafkaListener} 컨테이너에 자동으로 연결한다. */
  @Bean
  public DefaultErrorHandler kafkaErrorHandler(
      @Value("${fairplay.kafka.retry.initial-interval}") Duration initialInterval,
      @Value("${fairplay.kafka.retry.max-interval}") Duration maxInterval) {
    // 횟수와 전체 시간에 제한을 두지 않는다 (ExponentialBackOff 기본값)
    ExponentialBackOff backOff =
        new ExponentialBackOff(initialInterval.toMillis(), RETRY_MULTIPLIER);
    backOff.setMaxInterval(maxInterval.toMillis());

    DefaultErrorHandler errorHandler = new DefaultErrorHandler(backOff);
    // 기본 설정은 ClassCastException 같은 예외를 재시도 없이 건너뛴다. 그 목록을 비워 모든 예외를 재시도한다.
    errorHandler.setClassifications(Map.of(), true);
    errorHandler.setRetryListeners(KafkaConsumerConfig::logFailedDelivery);
    // 컨테이너가 재시도마다 스택 트레이스를 ERROR로 남기지 않게 한다. 실패는 logFailedDelivery가 남긴다.
    errorHandler.setLogLevel(KafkaException.Level.DEBUG);
    return errorHandler;
  }

  /**
   * 컨슈머 하나가 Error로 죽으면 Spring Kafka가 같은 리스너의 컨슈머를 모두 멈추고, 앱은 계속 떠 있다. 그 상태를 알 수 있게 남긴다. 원인 스택
   * 트레이스는 바로 앞에 Spring Kafka가 남긴다.
   *
   * <p>ConcurrentContainerStoppedEvent는 Error로 멈춰도 reason이 NORMAL이라 쓰지 않는다. 이 이벤트는 컨슈머마다 오지만 원인이 된
   * 컨슈머만 NORMAL이 아니다.
   */
  @EventListener
  void logAbnormalStop(ConsumerStoppedEvent event) {
    if (event.getReason() == ConsumerStoppedEvent.Reason.NORMAL) {
      return;
    }
    MessageListenerContainer consumer = event.getSource(MessageListenerContainer.class);
    log.error(
        "kafka consumer stopped abnormally, waitlist assignment is halted and will not recover"
            + " until restart group={} consumer={} reason={}",
        consumer.getGroupId(),
        consumer.getListenerId(),
        event.getReason());
  }

  /** 스택 트레이스는 첫 실패에만 남긴다. 예외 종류가 바뀌면 attempt가 1부터 다시 시작하므로 새 원인도 한 번은 남는다. */
  private static void logFailedDelivery(ConsumerRecord<?, ?> record, Exception e, int attempt) {
    Throwable cause = NestedExceptionUtils.getMostSpecificCause(e);
    log.warn(
        "event processing failed, will retry topic={} partition={} offset={} key={} attempt={}"
            + " error={}",
        record.topic(),
        record.partition(),
        record.offset(),
        record.key(),
        attempt,
        cause.getClass().getSimpleName() + ": " + cause.getMessage(),
        attempt == 1 ? e : null);
  }
}
