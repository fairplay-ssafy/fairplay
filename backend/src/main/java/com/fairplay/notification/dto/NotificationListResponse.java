package com.fairplay.notification.dto;

import java.util.List;

/** 알림 목록 (docs/api-spec.md 8번). unreadCount는 after와 상관없이 안 읽은 알림 전체 수다. */
public record NotificationListResponse(long unreadCount, List<NotificationResponse> items) {}
