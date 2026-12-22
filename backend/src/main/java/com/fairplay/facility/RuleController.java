package com.fairplay.facility;

import com.fairplay.facility.dto.AskRuleRequest;
import com.fairplay.facility.dto.RuleAnswerResponse;
import com.fairplay.global.response.ApiResponse;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequiredArgsConstructor
public class RuleController {

  private final RuleService ruleService;

  /** POST /api/facilities/{facilityId}/rules/ask — 이용 규정 Q&A. LLM 호출 비용 때문에 로그인이 필요하다. */
  @PostMapping("/api/facilities/{facilityId}/rules/ask")
  public ApiResponse<RuleAnswerResponse> ask(
      @PathVariable Long facilityId, @Valid @RequestBody AskRuleRequest request) {
    return ApiResponse.ok(ruleService.ask(facilityId, request.question()));
  }
}
