package com.fairplay.event;

import com.fairplay.event.domain.EventType;
import com.fairplay.event.payload.EventPayload;
import java.util.UUID;

/**
 * 이벤트 타입 하나의 처리기. 빈으로 등록하면 {@link ReservationEventHandlers}가 타입별로 연결한다. 타입마다 정확히 1개여야 한다.
 *
 * <p>{@link InboxService}의 트랜잭션 안에서 불린다. inbox 기록과 처리 결과가 함께 커밋되거나 함께 롤백돼야 하므로 아래를 지킨다.
 *
 * <ul>
 *   <li>{@code REQUIRES_NEW}로 트랜잭션을 나누지 않는다. 나누면 처리가 실패해도 그 부분만 커밋돼 재시도 때 두 번 처리된다.
 *   <li>외부 호출(Kafka 발행, HTTP)을 하지 않는다. 새 이벤트는 {@link OutboxRecorder}로 남긴다.
 *   <li>트랜잭션에 참여한 Service가 던진 예외를 잡아서 삼키지 않는다. 트랜잭션이 이미 rollback-only라 커밋이 실패하고 계속 재시도된다.
 *   <li>교착이나 잠금 대기 초과 같은 DB 예외도 잡지 않는다. MySQL이 교착을 풀며 inbox 기록까지 되돌리므로, 계속하면 처리 결과만 커밋된다.
 *   <li>예외를 던지면 성공할 때까지 횟수 제한 없이 재시도하고, 그동안 같은 파티션의 뒤 이벤트가 모두 기다린다. 대기자가 없는 것처럼 정상인
 *       상황은 예외로 던지지 않는다.
 *   <li>Error는 재시도하지 않고 컨슈머가 멈춘다. 잡거나 RuntimeException으로 감싸지 않는다.
 * </ul>
 */
public interface ReservationEventHandler<P extends EventPayload> {

  EventType eventType();

  Class<P> payloadType();

  /** eventId는 status_history에 원인 이벤트로 남길 때 쓴다. */
  void handle(UUID eventId, Long slotId, P payload);
}
