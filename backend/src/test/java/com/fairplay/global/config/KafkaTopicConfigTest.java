package com.fairplay.global.config;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.ServerSocket;
import org.apache.kafka.clients.admin.NewTopic;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.autoconfigure.kafka.KafkaAutoConfiguration;
import org.springframework.boot.test.context.ConfigDataApplicationContextInitializer;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

class KafkaTopicConfigTest {

  @Test
  @DisplayName("Kafka에 연결할 수 없어도 컨텍스트가 뜨고 토픽 정의는 파티션 3이다")
  void startsWithoutKafka() throws Exception {
    int closedPort;
    try (ServerSocket socket = new ServerSocket(0)) {
      closedPort = socket.getLocalPort();
    }

    new ApplicationContextRunner()
        .withInitializer(new ConfigDataApplicationContextInitializer())
        .withConfiguration(AutoConfigurations.of(KafkaAutoConfiguration.class))
        .withUserConfiguration(KafkaTopicConfig.class)
        .withPropertyValues(
            "spring.kafka.bootstrap-servers=localhost:" + closedPort,
            // 테스트를 빨리 끝내려고 대기 시간만 줄인다
            "spring.kafka.admin.operation-timeout=1s",
            "spring.kafka.admin.close-timeout=1s")
        .run(
            context -> {
              assertThat(context).hasNotFailed();
              NewTopic topic = context.getBean(NewTopic.class);
              assertThat(topic.name()).isEqualTo("reservation-events");
              assertThat(topic.numPartitions()).isEqualTo(3);
            });
  }
}
