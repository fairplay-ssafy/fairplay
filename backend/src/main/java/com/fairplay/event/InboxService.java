package com.fairplay.event;

import com.fairplay.event.payload.EventPayload;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 같은 이벤트가 여러 번 와도 한 번만 처리한다. inbox INSERT와 처리기 실행이 한 트랜잭션이다.
 *
 * <ul>
 *   <li>중복이면 처리기를 부르지 않고 정상으로 끝낸다.
 *   <li>처리기가 예외를 던지면 inbox INSERT까지 롤백돼, 다시 받았을 때 처음부터 처리한다.
 * </ul>
 */
@Slf4j
@Service
class InboxService {

  private final InboxRecorder inboxRecorder;
  private final ReservationEventHandlers handlers;
  private final String consumerGroup;

  InboxService(
      InboxRecorder inboxRecorder,
      ReservationEventHandlers handlers,
      @Value("${fairplay.kafka.consumer-group}") String consumerGroup) {
    this.inboxRecorder = inboxRecorder;
    this.handlers = handlers;
    this.consumerGroup = consumerGroup;
  }

  // 기본 설정은 checked 예외에 커밋한다. 처리기에서 새어 나오면 inbox만 남아 재시도가 중복으로 끝나고 이벤트를 잃는다
  @Transactional(rollbackFor = Exception.class)
  public void process(ReceivedEvent event) {
    EventPayload payload = event.payload();
    if (!inboxRecorder.insertIfAbsent(consumerGroup, event.eventId(), payload.eventType())) {
      // 최소 1회 발행이라 중복 수신은 정상이다
      log.info(
          "duplicate event skipped eventId={} eventType={} slotId={}",
          event.eventId(),
          payload.eventType(),
          event.slotId());
      return;
    }
    handle(handlers.get(payload.eventType()), event);
  }

  private static <P extends EventPayload> void handle(
      ReservationEventHandler<P> handler, ReceivedEvent event) {
    handler.handle(event.eventId(), event.slotId(), handler.payloadType().cast(event.payload()));
  }
}
