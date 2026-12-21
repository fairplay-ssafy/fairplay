package com.fairplay.event.payload;

import com.fairplay.event.domain.EventType;

/**
 * 이벤트 타입별 payload (docs/events.md). 처리에 필요한 나머지 값은 Consumer가 DB에서 다시 읽으므로 대상 id만 담는다.
 *
 * <p>타입과 payload가 어긋나지 않게 각 record가 자기 타입을 알려 준다. eventType()은 record 구성 요소도 getX 형태도 아니라서
 * JSON에는 나오지 않는다.
 */
public sealed interface EventPayload permits ReservationCancelledPayload, OfferExpiredPayload {

  EventType eventType();
}
