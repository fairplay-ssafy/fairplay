package com.fairplay.global.time;

import com.fairplay.global.response.ApiResponse;
import java.time.Clock;
import java.time.OffsetDateTime;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** GET /api/time — 서버 시각. 앱 첫 진입과 백그라운드 탭 복귀 때 호출한다 (docs/api-spec.md 3번). */
@RestController
@RequestMapping("/api/time")
@RequiredArgsConstructor
public class TimeController {

  private final Clock clock;

  @GetMapping
  public ApiResponse<ServerTimeResponse> getServerTime() {
    return ApiResponse.ok(new ServerTimeResponse(OffsetDateTime.now(clock)));
  }
}
