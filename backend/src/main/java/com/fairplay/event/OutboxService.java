package com.fairplay.event;

import com.fairplay.event.domain.OutboxEvent;
import com.fairplay.event.domain.OutboxStatus;
import java.util.List;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.Limit;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * {@link OutboxPoller}가 쓰는 outbox 조회·표시.
 *
 * <p>Kafka ack를 기다리는 동안 DB 트랜잭션을 잡고 있지 않도록 메서드마다 짧은 트랜잭션을 따로 연다. Poller 안에 두면 자기 호출이라
 * {@code @Transactional}이 적용되지 않아서 클래스를 나눴다.
 */
@Slf4j
@Service
@RequiredArgsConstructor
class OutboxService {

  static final int LAST_ERROR_MAX_LENGTH = 500;

  private final OutboxRepository outboxRepository;

  @Transactional(readOnly = true)
  public List<OutboxEvent> findPending(int limit) {
    return outboxRepository.findByStatusOrderByIdAsc(OutboxStatus.PENDING, Limit.of(limit));
  }

  @Transactional
  public void markPublished(Long id) {
    if (outboxRepository.markPublished(id) == 0) {
      // 이미 다른 실행이 발행 완료로 바꿨다. 중복 발행은 Inbox가 막으므로 오류가 아니다.
      log.warn("outbox event was not pending when marking published outboxId={}", id);
    }
  }

  @Transactional
  public void markFailed(Long id, String error) {
    if (outboxRepository.markFailed(id, truncate(error)) == 0) {
      log.warn("outbox event was not pending when marking failed outboxId={}", id);
    }
  }

  private static String truncate(String error) {
    return error.length() <= LAST_ERROR_MAX_LENGTH
        ? error
        : error.substring(0, LAST_ERROR_MAX_LENGTH);
  }
}
