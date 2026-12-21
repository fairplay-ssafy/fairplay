package com.fairplay.global.config;

import org.apache.kafka.clients.admin.NewTopic;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.config.TopicBuilder;

/**
 * 앱이 뜰 때 토픽을 만든다 (docs/events.md: 파티션 3). 이미 있는데 파티션이 3보다 적으면 3으로 늘린다. Kafka에 연결할 수 없으면 로그만
 * 남기고 앱은 뜬다.
 */
@Configuration
public class KafkaTopicConfig {

  static final int PARTITIONS = 3;

  @Bean
  public NewTopic reservationEventsTopic(@Value("${fairplay.kafka.topic}") String topic) {
    return TopicBuilder.name(topic).partitions(PARTITIONS).build();
  }
}
