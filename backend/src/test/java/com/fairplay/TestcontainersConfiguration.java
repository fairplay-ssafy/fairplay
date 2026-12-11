package com.fairplay;

import org.slf4j.LoggerFactory;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.testcontainers.containers.MySQLContainer;
import org.testcontainers.containers.output.Slf4jLogConsumer;
import org.testcontainers.kafka.KafkaContainer;
import org.testcontainers.utility.DockerImageName;

/**
 * 통합 테스트용 MySQL·Kafka 컨테이너. {@code @Import(TestcontainersConfiguration.class)}로 가져다 쓴다.
 *
 * <p>정합성(조건부 UPDATE, 승계, Outbox·Inbox) 테스트는 H2가 아니라 이 실제 MySQL·Kafka 위에서 돌린다.
 */
@TestConfiguration(proxyBeanMethods = false)
public class TestcontainersConfiguration {

  @Bean
  @ServiceConnection
  MySQLContainer<?> mysqlContainer() {
    return new MySQLContainer<>(DockerImageName.parse("mysql:8.0"))
        .withCommand("--character-set-server=utf8mb4", "--default-time-zone=+09:00");
  }

  @Bean
  @ServiceConnection
  KafkaContainer kafkaContainer() {
    // 컨테이너가 뜨지 않을 때 원인을 테스트 로그에서 볼 수 있게 Kafka 출력을 연결한다
    return new KafkaContainer(DockerImageName.parse("apache/kafka:3.8.1"))
        .withLogConsumer(new Slf4jLogConsumer(LoggerFactory.getLogger("kafka-container")));
  }
}
