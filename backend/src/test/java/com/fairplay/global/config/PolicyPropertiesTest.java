package com.fairplay.global.config;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.context.properties.bind.validation.BindValidationException;
import org.springframework.boot.test.context.ConfigDataApplicationContextInitializer;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

class PolicyPropertiesTest {

  private final ApplicationContextRunner runner =
      new ApplicationContextRunner()
          .withInitializer(new ConfigDataApplicationContextInitializer())
          .withUserConfiguration(PolicyConfig.class);

  @Test
  @DisplayName("기본 profile이면 application.yml의 정책값이 묶인다")
  void bindsDefaults() {
    runner.run(
        context -> {
          PolicyProperties policy = context.getBean(PolicyProperties.class);
          assertThat(policy.hold().minutes()).isEqualTo(10);
          assertThat(policy.succession().holdMinutes()).isEqualTo(10);
          assertThat(policy.payment().delaySeconds()).isEqualTo(30);
          assertThat(policy.payment().processingInterval()).isEqualTo(Duration.ofSeconds(1));
          assertThat(policy.reservation().expiryInterval()).isEqualTo(Duration.ofSeconds(5));
        });
  }

  @Test
  @DisplayName("demo profile이면 기한 1분·지연 70초로 덮어쓰고 주기는 기본값을 쓴다")
  void bindsDemo() {
    runner
        .withPropertyValues("spring.profiles.active=demo")
        .run(
            context -> {
              PolicyProperties policy = context.getBean(PolicyProperties.class);
              assertThat(policy.hold().minutes()).isEqualTo(1);
              assertThat(policy.succession().holdMinutes()).isEqualTo(1);
              assertThat(policy.payment().delaySeconds()).isEqualTo(70);
              assertThat(policy.payment().processingInterval()).isEqualTo(Duration.ofSeconds(1));
              assertThat(policy.reservation().expiryInterval()).isEqualTo(Duration.ofSeconds(5));
            });
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "fairplay.hold.minutes=0",
        "fairplay.hold.minutes=-1",
        "fairplay.succession.hold-minutes=0",
        "fairplay.succession.hold-minutes=-1",
        "fairplay.payment.delay-seconds=0",
        "fairplay.payment.delay-seconds=-1",
        "fairplay.payment.processing-interval=0s",
        "fairplay.payment.processing-interval=-1s",
        "fairplay.reservation.expiry-interval=0s",
        "fairplay.reservation.expiry-interval=-1s"
      })
  @DisplayName("정책값이 0이거나 음수면 컨텍스트가 뜨지 않는다")
  void rejectsNonPositive(String property) {
    runner
        .withPropertyValues(property)
        .run(
            context ->
                assertThat(context)
                    .getFailure()
                    .rootCause()
                    .isInstanceOf(BindValidationException.class));
  }
}
