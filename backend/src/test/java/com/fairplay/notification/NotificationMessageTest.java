package com.fairplay.notification;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.LocalDateTime;
import java.util.Locale;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

class NotificationMessageTest {

  // 2026-12-04는 금요일이다
  private static final NotificationTarget TARGET =
      new NotificationTarget(1L, "응봉공원 테니스장", LocalDateTime.of(2026, 12, 4, 20, 0), 10, 6000);

  @Test
  @DisplayName("OFFERED면 시설·일시·결제 시간을 안내한다")
  void offered() {
    assertThat(NotificationMessage.offered(TARGET))
        .isEqualTo(
            new NotificationMessage("자리가 잡혀 있어요", "응봉공원 테니스장 · 12/4 (금) 20:00 · 10분 안에 결제하세요"));
  }

  @Test
  @DisplayName("무료 슬롯의 OFFERED면 결제 대신 예약 확정 시간을 안내한다")
  void offeredFree() {
    NotificationTarget free =
        new NotificationTarget(1L, "응봉공원 테니스장", LocalDateTime.of(2026, 12, 4, 20, 0), 10, 0);

    assertThat(NotificationMessage.offered(free))
        .isEqualTo(
            new NotificationMessage("자리가 잡혀 있어요", "응봉공원 테니스장 · 12/4 (금) 20:00 · 10분 안에 예약을 확정하세요"));
  }

  @Test
  @DisplayName("유료 슬롯의 OFFER_EXPIRED면 기존 제목으로 시설·일시를 안내한다")
  void offerExpired() {
    assertThat(NotificationMessage.offerExpired(TARGET))
        .isEqualTo(
            new NotificationMessage("결제 기한이 지나 자리가 다음 순서로 넘어가요", "응봉공원 테니스장 · 12/4 (금) 20:00"));
  }

  @Test
  @DisplayName("무료 슬롯의 OFFER_EXPIRED면 결제 대신 수락 기한 만료를 안내한다")
  void offerExpiredFree() {
    NotificationTarget free =
        new NotificationTarget(1L, "응봉공원 테니스장", LocalDateTime.of(2026, 12, 4, 20, 0), 10, 0);

    assertThat(NotificationMessage.offerExpired(free))
        .isEqualTo(
            new NotificationMessage("수락 기한이 지나 자리가 다음 순서로 넘어가요", "응봉공원 테니스장 · 12/4 (금) 20:00"));
  }

  @Test
  @DisplayName("HANDED_OVER면 시설·일시를 안내한다")
  void handedOver() {
    assertThat(NotificationMessage.handedOver(TARGET))
        .isEqualTo(new NotificationMessage("다음 대기자에게 넘어갔어요", "응봉공원 테니스장 · 12/4 (금) 20:00"));
  }

  @Test
  @DisplayName("REFUNDED면 시설·일시·환불 금액을 안내한다")
  void refunded() {
    assertThat(NotificationMessage.refunded(TARGET, 6000))
        .isEqualTo(
            new NotificationMessage("결제 기한이 지나 자동으로 환불했어요", "응봉공원 테니스장 · 12/4 (금) 20:00 · 6,000원"));
  }

  @ParameterizedTest
  @CsvSource({
    "2026-01-05T09:00, 1/5 (월) 09:00",
    "2026-01-06T09:00, 1/6 (화) 09:00",
    "2026-01-07T09:00, 1/7 (수) 09:00",
    "2026-01-08T09:00, 1/8 (목) 09:00",
    "2026-01-09T09:00, 1/9 (금) 09:00",
    "2026-01-10T09:30, 1/10 (토) 09:30",
    "2026-10-11T21:00, 10/11 (일) 21:00"
  })
  @DisplayName("월·일은 앞에 0을 붙이지 않고 요일은 한글 한 글자, 시각은 24시간제로 쓴다")
  void formatsStartAt(LocalDateTime startAt, String expected) {
    NotificationTarget target = new NotificationTarget(1L, "시설", startAt, 10, 6000);

    assertThat(NotificationMessage.handedOver(target).body()).isEqualTo("시설 · " + expected);
  }

  @ParameterizedTest
  @CsvSource(
      delimiter = '|',
      value = {"0|0원", "900|900원", "6000|6,000원", "1234567|1,234,567원"})
  @DisplayName("금액은 천 단위마다 쉼표를 넣는다")
  void formatsAmount(int amount, String expected) {
    assertThat(NotificationMessage.refunded(TARGET, amount).body()).endsWith(" · " + expected);
  }

  // 독일어는 천 단위 구분 기호가 마침표라 금액이 기본 Locale을 따르면 드러난다
  @ParameterizedTest
  @ValueSource(strings = {"en-US", "de-DE"})
  @DisplayName("기본 Locale이 한국어가 아니어도 같은 문구다")
  void ignoresDefaultLocale(String languageTag) {
    Locale original = Locale.getDefault();
    Locale originalDisplay = Locale.getDefault(Locale.Category.DISPLAY);
    Locale originalFormat = Locale.getDefault(Locale.Category.FORMAT);
    try {
      Locale.setDefault(Locale.forLanguageTag(languageTag));

      assertThat(NotificationMessage.refunded(TARGET, 6000).body())
          .isEqualTo("응봉공원 테니스장 · 12/4 (금) 20:00 · 6,000원");
    } finally {
      Locale.setDefault(original);
      Locale.setDefault(Locale.Category.DISPLAY, originalDisplay);
      Locale.setDefault(Locale.Category.FORMAT, originalFormat);
    }
  }
}
