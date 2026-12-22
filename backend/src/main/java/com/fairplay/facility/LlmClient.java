package com.fairplay.facility;

import java.util.List;

/** 안내문을 근거로 질문에 답하는 LLM. 테스트에서는 가짜로 바꾼다. */
interface LlmClient {

  /**
   * @throws com.fairplay.global.error.BusinessException 호출 실패·시간 초과·응답 해석 실패면 INTERNAL_ERROR
   */
  Answer ask(String noticeText, String question);

  /** LLM이 말한 그대로의 값이다. 인용과 숫자는 {@link QuoteVerifier}로 확인하기 전에는 믿지 않는다. */
  record Answer(String answer, List<Quote> quotes) {}

  record Quote(String title, String excerpt) {}
}
