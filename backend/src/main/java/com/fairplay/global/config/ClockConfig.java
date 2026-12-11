package com.fairplay.global.config;

import java.time.Clock;
import java.time.ZoneId;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** 서버 시각은 Clock 빈으로 주입받는다 (테스트에서 고정 시각으로 바꿀 수 있게). 타임존은 Asia/Seoul. */
@Configuration
public class ClockConfig {

  public static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");

  @Bean
  public Clock clock() {
    return Clock.system(SEOUL);
  }
}
