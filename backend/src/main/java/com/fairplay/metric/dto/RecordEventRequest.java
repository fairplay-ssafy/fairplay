package com.fairplay.metric.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.util.Map;

/**
 * POST /api/events 요청. props는 JSON 객체 또는 null만 받는다. 배열·문자열·숫자는 Map으로 읽을 수 없어 400
 * INVALID_INPUT이 된다 (adr/78-event-props-size-limit.md). 본문에 userId가 있어도 읽지 않고 세션의 값만 쓴다.
 */
public record RecordEventRequest(
    @NotBlank(message = "세션 ID를 입력해 주세요") @Size(max = 64, message = "세션 ID는 64자 이하여야 해요")
        String sessionId,
    @NotBlank(message = "이벤트 이름을 입력해 주세요") @AllowedEventName String name,
    Map<String, Object> props) {}
