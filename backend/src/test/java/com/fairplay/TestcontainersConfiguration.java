package com.fairplay;

import org.slf4j.LoggerFactory;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.testcontainers.DockerClientFactory;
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
    KafkaContainer kafka =
        new KafkaContainer(DockerImageName.parse("apache/kafka:3.8.1"))
            .withLogConsumer(new Slf4jLogConsumer(LoggerFactory.getLogger("kafka-container")));

    // Apple Silicon Docker(arm64)에서는 이미지의 JDK 21.0.4가 SVE 탐지 중 SIGILL로 죽는다 (#92).
    // KAFKA_OPTS가 아니라 JAVA_TOOL_OPTIONS인 이유: 시작 스크립트가 KAFKA_OPTS를 붙이기 전에
    // java -version 검사를 먼저 실행하고, 그 JVM이 먼저 죽는다. JAVA_TOOL_OPTIONS는 모든 JVM에 적용된다.
    // 조건부인 이유: x86 JVM은 UseSVE를 모르는 옵션으로 보고 시작에 실패할 수 있다.
    // 판정은 호스트 os.arch가 아니라 Docker 데몬 아키텍처로 한다 (Rosetta에서 JVM은 x86으로 보일 수 있다).
    if (isArm64DockerDaemon()) {
      kafka.withEnv("JAVA_TOOL_OPTIONS", "-XX:UseSVE=0");
    }
    return kafka;
  }

  private static boolean isArm64DockerDaemon() {
    String arch = DockerClientFactory.instance().getInfo().getArchitecture();
    return "aarch64".equalsIgnoreCase(arch) || "arm64".equalsIgnoreCase(arch);
  }
}
