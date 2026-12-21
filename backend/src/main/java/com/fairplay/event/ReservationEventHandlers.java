package com.fairplay.event;

import com.fairplay.event.domain.EventType;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Component;

/**
 * 이벤트 타입별 처리기 등록소.
 *
 * <p>처리기가 없는 이벤트를 실행 중에 만나면 버리거나 영영 재시도하게 된다. 그래서 앱이 뜰 때 모든 타입에 처리기가 정확히 1개인지 확인하고,
 * 아니면 시작을 실패시킨다.
 */
@Component
class ReservationEventHandlers {

  private final Map<EventType, ReservationEventHandler<?>> handlers =
      new EnumMap<>(EventType.class);

  ReservationEventHandlers(List<ReservationEventHandler<?>> candidates) {
    for (ReservationEventHandler<?> handler : candidates) {
      ReservationEventHandler<?> existing = handlers.putIfAbsent(handler.eventType(), handler);
      if (existing != null) {
        throw new IllegalStateException(
            "more than one handler for "
                + handler.eventType()
                + ": "
                + existing.getClass().getName()
                + ", "
                + handler.getClass().getName());
      }
    }
    for (EventType eventType : EventType.values()) {
      if (!handlers.containsKey(eventType)) {
        throw new IllegalStateException("no handler for " + eventType);
      }
    }
  }

  ReservationEventHandler<?> get(EventType eventType) {
    return handlers.get(eventType);
  }
}
