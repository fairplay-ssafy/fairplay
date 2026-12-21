package com.fairplay.notification;

import java.time.format.DateTimeFormatter;
import java.util.Locale;

/** 알림 4종의 제목·본문. 서버의 기본 Locale과 상관없이 항상 한국어 형식으로 만든다. */
record NotificationMessage(String title, String body) {

  private static final String SEPARATOR = " · ";
  private static final DateTimeFormatter START_AT_FORMAT =
      DateTimeFormatter.ofPattern("M/d (E) HH:mm", Locale.KOREAN);

  static NotificationMessage offered(NotificationTarget target) {
    return new NotificationMessage(
        "자리가 잡혀 있어요", facilityAndTime(target) + SEPARATOR + target.holdMinutes() + "분 안에 결제하세요");
  }

  static NotificationMessage offerExpired(NotificationTarget target) {
    return new NotificationMessage("기한이 지나 다음 대기자에게 넘어갔어요", facilityAndTime(target));
  }

  static NotificationMessage handedOver(NotificationTarget target) {
    return new NotificationMessage("다음 대기자에게 넘어갔어요", facilityAndTime(target));
  }

  static NotificationMessage refunded(NotificationTarget target, int amount) {
    return new NotificationMessage(
        "결제 기한이 지나 자동으로 환불했어요",
        facilityAndTime(target) + SEPARATOR + String.format(Locale.KOREAN, "%,d원", amount));
  }

  private static String facilityAndTime(NotificationTarget target) {
    return target.facilityName() + SEPARATOR + START_AT_FORMAT.format(target.startAt());
  }
}
