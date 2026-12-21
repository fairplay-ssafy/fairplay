package com.fairplay.notification;

import java.time.LocalDateTime;

/** 알림을 받을 사람과 문구에 넣을 예약 정보. startAt은 서울 현지 시각이다. */
record NotificationTarget(
    Long userId, String facilityName, LocalDateTime startAt, long holdMinutes) {}
