package com.fairplay.payment;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
@RequiredArgsConstructor
@Slf4j
public class DelayedPaymentScheduler {
  private final DelayedPaymentService service;

  @Scheduled(fixedDelayString = "${fairplay.payment.processing-interval:1s}")
  public void processDue() {
    for (Long id : service.findDueIds()) {
      try {
        service.process(id);
      } catch (RuntimeException e) {
        log.error("delayed payment failed paymentId={}", id, e);
      }
    }
  }
}
