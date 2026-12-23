package com.fairplay.facility.dto;

import java.time.LocalDate;
import java.util.List;

/** POST /api/ai/chat 응답 (docs/api-spec.md). type에 따라 쓰지 않는 값은 null, 목록은 빈 배열이다. */
public record AiChatResponse(
    Type type,
    String message,
    Search search,
    List<FacilitySummaryResponse> items,
    Facility facility,
    RuleAnswerResponse rule,
    List<String> choices) {

  public enum Type {
    FACILITIES,
    RULE,
    NOTICE
  }

  /** 실제로 검색한 조건. */
  public record Search(
      LocalDate date, String place, String sport, String timeFrom, String timeTo) {}

  public record Facility(Long facilityId, String name) {}

  public static AiChatResponse facilities(
      String message, Search search, List<FacilitySummaryResponse> items) {
    return new AiChatResponse(Type.FACILITIES, message, search, items, null, null, List.of());
  }

  public static AiChatResponse rule(String message, Facility facility, RuleAnswerResponse rule) {
    return new AiChatResponse(Type.RULE, message, null, List.of(), facility, rule, List.of());
  }

  public static AiChatResponse notice(String message, Search search, List<String> choices) {
    return new AiChatResponse(Type.NOTICE, message, search, List.of(), null, null, choices);
  }
}
