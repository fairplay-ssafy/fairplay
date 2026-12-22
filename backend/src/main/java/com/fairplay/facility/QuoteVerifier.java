package com.fairplay.facility;

import java.math.BigDecimal;
import java.text.Normalizer;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.springframework.stereotype.Component;

/** LLM의 답을 서버가 확인한다 (docs/api-spec.md 이용 규정 Q&A). */
@Component
class QuoteVerifier {

  /** 공백을 뺀 인용이 이보다 짧으면 어디에나 있을 수 있는 말이라 근거로 보지 않는다. */
  private static final int MIN_EXCERPT_LENGTH = 10;

  private static final String NUMBER = "\\d+(?:,\\d{3})*(?:\\.\\d+)?";

  /** 숫자와 뒤에 붙은 한글 단위. 예: 6,000 / 3만 / 1만 5천 */
  private static final String VALUE =
      NUMBER + "(?:\\s*[만천백]+(?:\\s*" + NUMBER + "(?=\\s*[만천백]))?)*";

  private static final Pattern VALUE_PATTERN = Pattern.compile(VALUE);

  /** 금액(원)·비율(%) 표현. 10~20%처럼 범위면 앞의 숫자도 함께 잡는다. */
  private static final Pattern MONEY_OR_RATE =
      Pattern.compile("((?:" + VALUE + "\\s*[~∼-]\\s*)*" + VALUE + ")\\s*(?:원|%|퍼센트|프로(?!그램))");

  private static final Pattern TOKEN = Pattern.compile("(" + NUMBER + ")|([만천백])");

  /** 안내문에 실제로 있는 인용만 남긴다. 공백 차이는 무시한다. */
  List<LlmClient.Quote> verify(String noticeText, List<LlmClient.Quote> quotes) {
    String notice = removeSpaces(noticeText);
    return quotes.stream()
        .filter(
            quote -> {
              String excerpt = removeSpaces(quote.excerpt());
              return excerpt.codePointCount(0, excerpt.length()) >= MIN_EXCERPT_LENGTH
                  && notice.contains(excerpt);
            })
        .toList();
  }

  /**
   * 답의 금액·비율 숫자가 모두 인용에 있는지 본다. 인용 쪽은 요금표처럼 "원" 없이 적힌 숫자도 있어 단위를 따지지 않고 값만 비교한다. 쉼표와
   * 만·천·백 단위는 값으로 바꿔 비교한다.
   */
  boolean amountsAreQuoted(String answer, List<LlmClient.Quote> quotes) {
    Set<BigDecimal> quoted = new HashSet<>();
    for (LlmClient.Quote quote : quotes) {
      Matcher matcher = VALUE_PATTERN.matcher(normalize(quote.excerpt()));
      while (matcher.find()) {
        quoted.add(valueOf(matcher.group()));
      }
    }
    Matcher matcher = MONEY_OR_RATE.matcher(normalize(answer));
    while (matcher.find()) {
      Matcher values = VALUE_PATTERN.matcher(matcher.group(1));
      while (values.find()) {
        if (!quoted.contains(valueOf(values.group()))) {
          return false;
        }
      }
    }
    return true;
  }

  /** 전각 숫자·％·￦ 같은 호환 문자를 보통 글자로 바꾼다. */
  private static String normalize(String text) {
    return Normalizer.normalize(text, Normalizer.Form.NFKC);
  }

  private static BigDecimal valueOf(String value) {
    BigDecimal total = BigDecimal.ZERO; // 만 단위까지 끝난 값
    BigDecimal section = BigDecimal.ZERO; // 만 아래의 천·백 값
    BigDecimal number = null;
    Matcher matcher = TOKEN.matcher(value);
    while (matcher.find()) {
      if (matcher.group(1) != null) {
        number = new BigDecimal(matcher.group(1).replace(",", ""));
        continue;
      }
      switch (matcher.group(2)) {
        case "만" -> {
          BigDecimal base = section.add(number == null ? BigDecimal.ZERO : number);
          total =
              total.add(
                  base.signum() == 0 ? BigDecimal.ONE.movePointRight(4) : base.movePointRight(4));
          section = BigDecimal.ZERO;
        }
        case "천" -> section = section.add(orOne(number).movePointRight(3));
        default -> section = section.add(orOne(number).movePointRight(2));
      }
      number = null;
    }
    BigDecimal rest = number == null ? BigDecimal.ZERO : number;
    return total.add(section).add(rest).stripTrailingZeros();
  }

  private static BigDecimal orOne(BigDecimal number) {
    return number == null ? BigDecimal.ONE : number;
  }

  private static String removeSpaces(String text) {
    StringBuilder result = new StringBuilder(text.length());
    text.codePoints()
        .filter(c -> !Character.isWhitespace(c) && !Character.isSpaceChar(c))
        .forEach(result::appendCodePoint);
    return result.toString();
  }
}
