package com.fairplay.global.config;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import java.time.Duration;
import org.hibernate.validator.constraints.time.DurationMin;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/**
 * 정책값 (요구사항 명세서 1-1). 기본값은 application.yml, 시연 모드 값은 application-demo.yml에 둔다. 0 이하이거나 빠지면 앱이
 * 뜨지 않는다.
 *
 * <p>기한은 이 값을 SQL에 넘겨 DB NOW(6) 기준으로 계산한다. Java 시각으로 기한을 비교하지 않는다.
 *
 * <p>{@code @Scheduled} 주기(processingInterval, expiryInterval)는 애노테이션이 같은 키를 직접 읽는다. 여기서는 값 검증만
 * 한다.
 */
@Validated
@ConfigurationProperties("fairplay")
public record PolicyProperties(
    @Valid @NotNull Hold hold,
    @Valid @NotNull Succession succession,
    @Valid @NotNull Payment payment,
    @Valid @NotNull Reservation reservation) {

  /** 선착순 임시 예약의 결제·확정 기한(분) */
  public record Hold(@Positive int minutes) {}

  /** 승계 임시 예약의 결제·무료 수락 기한(분) */
  public record Succession(@Positive int holdMinutes) {}

  /** DELAY 시나리오의 가짜 PG 응답 지연(초)과 지연 결제 처리 주기 */
  public record Payment(
      @Positive int delaySeconds, @NotNull @DurationMin(millis = 1) Duration processingInterval) {}

  /** 만료 대상 예약을 찾는 주기 */
  public record Reservation(@NotNull @DurationMin(millis = 1) Duration expiryInterval) {}
}
