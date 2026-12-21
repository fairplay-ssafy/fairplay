package com.fairplay.event;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;

/**
 * reservation-events를 받아 {@link InboxService}로 처리한다.
 *
 * <ul>
 *   <li>DB 커밋 → 오프셋 커밋 순서다. 이 클래스에는 {@code @Transactional}을 붙이지 않고, Service가 커밋하고 돌아온 뒤 컨테이너가
 *       오프셋을 커밋한다. 그 사이에 앱이 죽으면 다시 받고, 중복은 Inbox가 거른다.
 *   <li>처리 중 난 Exception은 잡지 않는다. KafkaConsumerConfig의 에러 핸들러가 성공할 때까지 재시도한다. 건너뛰면 배정이 누락된다.
 *   <li>Error도 잡지 않는다. 재시도하지 않고 컨슈머가 멈춘다.
 *   <li>읽을 수 없는 메시지만 건너뛴다. 재시도해도 결과가 같고 뒤 이벤트를 막기만 한다.
 * </ul>
 */
@Slf4j
@Component
@RequiredArgsConstructor
class ReservationEventConsumer {

  private final EventMessageParser eventMessageParser;
  private final InboxService inboxService;

  @KafkaListener(topics = "${fairplay.kafka.topic}", groupId = "${fairplay.kafka.consumer-group}")
  void consume(ConsumerRecord<String, String> record) {
    ReceivedEvent event;
    try {
      event = eventMessageParser.parse(record.value());
    } catch (UnreadableEventException e) {
      log.error(
          "unreadable event skipped topic={} partition={} offset={} key={} reason={}",
          record.topic(),
          record.partition(),
          record.offset(),
          record.key(),
          e.getMessage());
      return;
    }
    // try 밖에서 부른다. 처리기의 예외가 "읽을 수 없는 메시지"로 건너뛰어지면 안 된다.
    inboxService.process(event);
  }
}
