package com.fairplay.facility;

import com.fairplay.facility.dto.RuleAnswerResponse;
import com.fairplay.global.error.BusinessException;
import com.fairplay.global.error.ErrorCode;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

/**
 * 이용 규정 Q&A (docs/api-spec.md POST /api/facilities/{facilityId}/rules/ask).
 *
 * <p>{@code @Transactional}을 붙이지 않는다. LLM 호출이 최대 수십 초라 트랜잭션 안에 두면 DB 연결을 붙잡는다. 조회는 한 문장이다.
 */
@Slf4j
@Service
class RuleService {

  /** 노쇼를 묻는 질문은 인용도 노쇼를 말해야 한다. LLM이 본인 확인 규정을 노쇼 규정으로 읽는 일이 있다. */
  private static final Pattern NO_SHOW = Pattern.compile("노쇼|미이용|불참");

  private static final Pattern PHONE = Pattern.compile("0\\d{1,2}-\\d{3,4}-\\d{4}|1\\d{3}-\\d{4}");

  private final RuleFacilityReader ruleFacilityReader;
  private final LlmClient llmClient;
  private final QuoteVerifier quoteVerifier;
  private final int noticeMaxChars;
  private final String cancelPolicyNotice;

  RuleService(
      RuleFacilityReader ruleFacilityReader,
      LlmClient llmClient,
      QuoteVerifier quoteVerifier,
      @Value("${fairplay.llm.notice-max-chars}") int noticeMaxChars,
      @Value("${fairplay.cancel.deadline-minutes}") int cancelDeadlineMinutes) {
    this.ruleFacilityReader = ruleFacilityReader;
    this.llmClient = llmClient;
    this.quoteVerifier = quoteVerifier;
    this.noticeMaxChars = noticeMaxChars;
    this.cancelPolicyNotice =
        "위 내용은 시설 안내문 기준이에요. 이 앱의 모의 예약에는 이용 시작 "
            + duration(cancelDeadlineMinutes)
            + " 전까지 취소할 수 있고, 유료 예약은 전액 환불(모의)되는 정책이 적용돼요.";
  }

  RuleAnswerResponse ask(Long facilityId, String question) {
    RuleFacilityReader.Row facility =
        ruleFacilityReader
            .find(facilityId)
            .orElseThrow(() -> new BusinessException(ErrorCode.NOT_FOUND));
    if (facility.noticeText() == null || facility.noticeText().isBlank()) {
      return new RuleAnswerResponse.Unanswered(phoneOf(facility));
    }

    String notice = truncate(facility.noticeText(), noticeMaxChars);
    LlmClient.Answer answer = llmClient.ask(notice, question);
    List<LlmClient.Quote> quotes = quoteVerifier.verify(notice, answer.quotes());
    if (answer.answer() == null || answer.answer().isBlank() || quotes.isEmpty()) {
      return unanswered(facilityId, facility, "no-verified-quote");
    }
    if (!quoteVerifier.amountsAreQuoted(answer.answer(), quotes)) {
      return unanswered(facilityId, facility, "unquoted-amount");
    }
    if (NO_SHOW.matcher(question).find()
        && quotes.stream().noneMatch(quote -> NO_SHOW.matcher(quote.excerpt()).find())) {
      return unanswered(facilityId, facility, "no-show-not-quoted");
    }

    // 서버가 붙이는 앱 정책 문구는 안내문 인용이 아니므로 위의 숫자 확인 뒤에 붙인다
    String text =
        mentionsCancel(question, quotes)
            ? answer.answer() + " " + cancelPolicyNotice
            : answer.answer();
    return new RuleAnswerResponse.Answered(
        text,
        quotes.stream()
            .map(quote -> new RuleAnswerResponse.Source(quote.title(), quote.excerpt()))
            .toList());
  }

  private static RuleAnswerResponse unanswered(
      Long facilityId, RuleFacilityReader.Row facility, String reason) {
    log.info("rule question unanswered facilityId={} reason={}", facilityId, reason);
    return new RuleAnswerResponse.Unanswered(phoneOf(facility));
  }

  /** 원본 값에는 번호가 두 개이거나 가려진 값(***)도 있다. 첫 번호 하나만 내리고, 번호가 없으면 null이다. */
  private static String phoneOf(RuleFacilityReader.Row facility) {
    if (facility.phone() == null) {
      return null;
    }
    Matcher matcher = PHONE.matcher(facility.phone());
    return matcher.find() ? matcher.group() : null;
  }

  private static boolean mentionsCancel(String question, List<LlmClient.Quote> quotes) {
    return mentionsCancel(question)
        || quotes.stream().anyMatch(quote -> mentionsCancel(quote.excerpt()));
  }

  private static boolean mentionsCancel(String text) {
    // 직권취소는 시설이 예약을 없애는 제재라 이용자의 취소·환불 안내를 붙일 일이 아니다
    String rest = text.replaceAll("직권\\s*취소", "");
    return rest.contains("취소") || rest.contains("환불");
  }

  private static String duration(int minutes) {
    return minutes % 60 == 0 ? minutes / 60 + "시간" : minutes + "분";
  }

  /** 앞 maxChars 글자. 두 char로 된 글자(이모지 등)는 중간에서 자르지 않는다. */
  private static String truncate(String text, int maxChars) {
    if (text.length() <= maxChars) {
      return text;
    }
    int end = Character.isHighSurrogate(text.charAt(maxChars - 1)) ? maxChars - 1 : maxChars;
    return text.substring(0, end);
  }
}
