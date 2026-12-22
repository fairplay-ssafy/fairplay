package com.fairplay.facility.dto;

import java.util.List;

/**
 * 이용 규정 Q&A 응답 (docs/api-spec.md). 근거를 찾은 응답에는 phone 키가 없고, 못 찾은 응답에는 answer가 null로 있고 phone이 있어서
 * record를 나눴다.
 */
public sealed interface RuleAnswerResponse {

  record Answered(boolean answered, String answer, List<Source> sources)
      implements RuleAnswerResponse {

    public Answered(String answer, List<Source> sources) {
      this(true, answer, sources);
    }
  }

  /** phone은 시설 전화번호가 없으면 null이다. */
  record Unanswered(boolean answered, String answer, List<Source> sources, String phone)
      implements RuleAnswerResponse {

    public Unanswered(String phone) {
      this(false, null, List.of(), phone);
    }
  }

  /** excerpt는 안내문에 있는 것을 서버가 확인한 문장이다. */
  record Source(String title, String excerpt) {}
}
