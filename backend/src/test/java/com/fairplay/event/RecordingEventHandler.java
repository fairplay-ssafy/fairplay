package com.fairplay.event;

import com.fairplay.event.domain.EventType;
import com.fairplay.event.payload.EventPayload;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.IntConsumer;

/**
 * 불린 순서를 기록하고, eventId별로 정한 동작을 실행하는 테스트용 처리기.
 *
 * <p>동작 안에서 단언(AssertionError)을 쓰지 않는다. Error가 나면 리스너 컨테이너가 멈춰 원인을 알기 어렵다.
 */
class RecordingEventHandler<P extends EventPayload> implements ReservationEventHandler<P> {

  private final EventType eventType;
  private final Class<P> payloadType;
  private final List<UUID> calls = new CopyOnWriteArrayList<>();
  private final Map<UUID, P> payloads = new ConcurrentHashMap<>();
  private final Map<UUID, IntConsumer> behaviors = new ConcurrentHashMap<>();

  RecordingEventHandler(EventType eventType, Class<P> payloadType) {
    this.eventType = eventType;
    this.payloadType = payloadType;
  }

  /** 이 이벤트로 불릴 때마다 몇 번째 호출인지(1부터) 넘겨 실행한다. */
  void on(UUID eventId, IntConsumer behavior) {
    behaviors.put(eventId, behavior);
  }

  List<UUID> calls() {
    return List.copyOf(calls);
  }

  int callCount(UUID eventId) {
    return Collections.frequency(calls, eventId);
  }

  P payload(UUID eventId) {
    return payloads.get(eventId);
  }

  void reset() {
    calls.clear();
    payloads.clear();
    behaviors.clear();
  }

  @Override
  public EventType eventType() {
    return eventType;
  }

  @Override
  public Class<P> payloadType() {
    return payloadType;
  }

  @Override
  public void handle(UUID eventId, Long slotId, P payload) {
    calls.add(eventId);
    payloads.put(eventId, payload);
    behaviors.getOrDefault(eventId, call -> {}).accept(callCount(eventId));
  }
}
