package com.fairplay.facility;

import com.fairplay.facility.dto.AiChatRequest;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;

/** 질문을 보고 어떤 도구를 어떤 값으로 부를지만 고르는 LLM. 테스트에서는 가짜로 바꾼다. */
interface ToolSelector {

  /**
   * @return 도구를 부르지 않는 요청이면 비어 있다
   * @throws com.fairplay.global.error.BusinessException 호출 실패·시간 초과·응답 해석 실패면 INTERNAL_ERROR
   */
  Optional<Selection> select(Question question);

  /**
   * @param today DB의 오늘
   * @param facilityName 시설 페이지에서 연 대화면 그 시설 이름, 아니면 null
   * @param sports 고를 수 있는 종목
   */
  record Question(
      LocalDate today,
      String facilityName,
      List<String> sports,
      List<AiChatRequest.Turn> history,
      String message) {}

  /** LLM이 말한 그대로의 값이다. 모든 값은 null일 수 있고, 쓰는 쪽에서 확인한다. */
  sealed interface Selection {

    record Search(String date, String place, String sport, String timeFrom, String timeTo)
        implements Selection {}

    record Rules(String facilityName, String question) implements Selection {}
  }
}
