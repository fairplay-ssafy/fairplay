package com.fairplay.event;

import com.fairplay.event.payload.EventPayload;
import java.util.UUID;

/** 검증을 통과한 수신 이벤트. 모든 값이 null이 아니다. */
record ReceivedEvent(UUID eventId, Long slotId, EventPayload payload) {}
