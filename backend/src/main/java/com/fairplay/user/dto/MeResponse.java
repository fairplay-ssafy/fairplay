package com.fairplay.user.dto;

import com.fairplay.user.domain.User;

/** GET·PATCH /api/me 응답 (docs/api-spec.md 3번). */
public record MeResponse(
    Long userId, String email, String name, boolean notifyOptIn, boolean isDemo) {

  public static MeResponse from(User user) {
    return new MeResponse(
        user.getId(), user.getEmail(), user.getName(), user.isNotifyOptIn(), user.isDemo());
  }
}
