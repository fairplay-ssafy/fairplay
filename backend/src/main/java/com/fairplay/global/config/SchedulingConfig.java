package com.fairplay.global.config;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;

/**
 * {@code @Scheduled}를 켠다. 테스트는 fairplay.scheduling.enabled=false로 끄고 스케줄 메서드를 직접 불러, 뒤에서 도는 작업이
 * 결과를 바꾸지 않게 한다.
 */
@Configuration
@EnableScheduling
@ConditionalOnProperty(
    name = "fairplay.scheduling.enabled",
    havingValue = "true",
    matchIfMissing = true)
public class SchedulingConfig {}
