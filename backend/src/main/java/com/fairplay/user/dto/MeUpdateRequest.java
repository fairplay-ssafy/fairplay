package com.fairplay.user.dto;

/**
 * PATCH /api/me 요청 (docs/api-spec.md 3번). 바꿀 수 있는 값은 알림 수신 동의 하나다.
 *
 * <p>누락과 false를 구분하려고 wrapper(Boolean)로 받는다. 다른 필드는 받지 않고 무시한다.
 */
public record MeUpdateRequest(Boolean notifyOptIn) {}
