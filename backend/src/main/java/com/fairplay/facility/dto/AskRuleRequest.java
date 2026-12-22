package com.fairplay.facility.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/** POST /api/facilities/{facilityId}/rules/ask 요청. 길이는 앞뒤 공백을 뺀 값으로 센다. */
public record AskRuleRequest(
    @NotBlank(message = "질문을 입력해 주세요") @Size(max = 200, message = "질문은 200자까지 입력할 수 있어요")
        String question) {

  public AskRuleRequest {
    question = question == null ? null : question.strip();
  }
}
