package com.fairplay.notification;

import java.time.LocalDateTime;

/** 알림을 받을 사람과 문구에 넣을 예약 정보. startAt은 서울 현지 시각이고 price는 슬롯 가격(원)이다. 0이면 무료다. */
record NotificationTarget(
    Long userId, String facilityName, LocalDateTime startAt, long holdMinutes, int price) {

  boolean free() {
    return price == 0;
  }
}
