package com.fairplay.metric;

import com.fairplay.global.response.ApiResponse;
import com.fairplay.metric.dto.RecordEventRequest;
import com.fairplay.user.LoginUser;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequiredArgsConstructor
public class EventLogController {

  private final EventLogService eventLogService;

  /**
   * POST /api/events — 행동 로그 (docs/api-spec.md 9번). 로그인하지 않아도 받는다(SecurityConfig permitAll). CSRF
   * 검증은 다른 공개 POST와 같이 적용된다.
   */
  @PostMapping("/api/events")
  @ResponseStatus(HttpStatus.ACCEPTED)
  public ApiResponse<Void> record(
      @AuthenticationPrincipal LoginUser user, @Valid @RequestBody RecordEventRequest request) {
    eventLogService.record(user == null ? null : user.userId(), request);
    return ApiResponse.ok();
  }
}
