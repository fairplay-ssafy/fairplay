package com.fairplay.event;

import com.fairplay.event.domain.OutboxEvent;
import com.fairplay.event.payload.EventPayload;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.Objects;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * 발행할 이벤트를 outbox에 저장한다. Kafka로 보내는 일은 {@link OutboxPoller}가 커밋 뒤에 한다.
 *
 * <p>이벤트는 상태 변경과 같은 트랜잭션에서 남아야 한다 (상태 변경이 롤백되면 이벤트도 없어야 한다). 그래서 MANDATORY로 호출 쪽
 * 트랜잭션에 참여만 하고, 트랜잭션 없이 부르면 IllegalTransactionStateException으로 실패한다.
 *
 * <p>잘못된 인자는 프로그래밍 오류라서 BusinessException이 아니라 표준 예외로 던진다.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class OutboxRecorder {

  private final OutboxRepository outboxRepository;
  private final ObjectMapper objectMapper;

  /** 새 이벤트의 eventId를 돌려준다. 같은 전이의 status_history에 원인 이벤트로 남길 때 쓴다. */
  @Transactional(propagation = Propagation.MANDATORY)
  public UUID record(Long slotId, EventPayload payload) {
    Objects.requireNonNull(slotId, "slotId");
    Objects.requireNonNull(payload, "payload");

    UUID eventId = UUID.randomUUID();
    OutboxEvent saved =
        outboxRepository.save(
            OutboxEvent.builder()
                .eventId(eventId)
                .eventType(payload.eventType())
                .slotId(slotId)
                .payload(toJson(payload))
                .build());
    log.debug(
        "outbox event recorded outboxId={} eventId={} eventType={} slotId={}",
        saved.getId(),
        eventId,
        payload.eventType(),
        slotId);
    return eventId;
  }

  private String toJson(EventPayload payload) {
    try {
      return objectMapper.writeValueAsString(payload);
    } catch (JsonProcessingException e) {
      throw new IllegalArgumentException("payload cannot be serialized: " + payload, e);
    }
  }
}
