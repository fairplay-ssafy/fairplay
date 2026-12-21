package com.fairplay.global.config;

import java.time.Duration;
import java.util.Map;
import lombok.extern.slf4j.Slf4j;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.NestedExceptionUtils;
import org.springframework.kafka.KafkaException;
import org.springframework.kafka.listener.DefaultErrorHandler;
import org.springframework.util.backoff.ExponentialBackOff;

/**
 * Consumer 처리 실패를 성공할 때까지 재시도한다. 이벤트를 건너뛰면 취소된 자리가 아무에게도 배정되지 않기 때문이다.
 *
 * <p>대신 계속 실패하는 이벤트가 있으면 그 파티션의 뒤 이벤트가 모두 기다린다. 경고 로그의 attempt로 드러난다.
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
