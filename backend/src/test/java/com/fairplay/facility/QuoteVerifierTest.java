package com.fairplay.facility;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class QuoteVerifierTest {

  private final QuoteVerifier verifier = new QuoteVerifier();

  @Test
  @DisplayName("줄바꿈·전각 공백·NBSP 차이가 있어도 원문에 있는 인용으로 본다")
  void ignoresSpaces() {
    String notice = "우천 시\n이용료를\u3000전액\u00a0환불합니다.";

    assertThat(verifier.verify(notice, quotes("우천시 이용료를 전액 환불합니다."))).hasSize(1);
  }

  @Test
  @DisplayName("원문에 없거나, 비었거나, 공백을 뺀 10자 미만인 인용은 버린다")
  void dropsUnverified() {
    String notice = "가나 다라 마바 사아 자차 카타";

    assertThat(verifier.verify(notice, quotes("", "   ", "가나 다라 마바 사아 자", "원문에는 없는 긴 문장입니다")))
        .isEmpty();
    assertThat(verifier.verify(notice, quotes("가나 다라 마바 사아 자차"))).hasSize(1);
  }

  @ParameterizedTest
  @CsvSource(
      delimiter = '|',
      value = {
        "요금은 6000원이에요 | 요금 6,000 | true",
        "요금은 6,000원이에요 | 요금(원) 6000 | true",
        "요금은 1만 5천원이에요 | 요금 15,000원 | true",
        "요금은 15,000원이에요 | 요금 1만5천원 | true",
        "요금은 3만원이에요 | 요금 30,000원 | true",
        "요금은 6,000원이에요 | 요금 16,000원 | false",
        "50%를 환불해요 | 이용료의 50 % 환불 | true",
        "50％를 환불해요 | 이용료의 50% 환불 | true",
        "90퍼센트를 환불해요 | 이용료의 50% 환불 | false",
        "10~20%를 공제해요 | 20% 공제 | false",
        "3일 전 18시까지예요 | 사용 1일 전까지 | true",
      })
  @DisplayName("답의 금액·비율 숫자가 인용에 있는지 값으로 비교한다")
  void comparesAmounts(String answer, String excerpt, boolean expected) {
    assertThat(verifier.amountsAreQuoted(answer, quotes(excerpt))).isEqualTo(expected);
  }

  private static List<LlmClient.Quote> quotes(String... excerpts) {
    return List.of(excerpts).stream().map(e -> new LlmClient.Quote("제목", e)).toList();
  }
}
