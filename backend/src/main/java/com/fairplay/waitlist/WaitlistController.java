package com.fairplay.waitlist;

import com.fairplay.global.error.BusinessException;
import com.fairplay.global.error.ErrorCode;
import com.fairplay.global.response.ApiResponse;
import com.fairplay.user.LoginUser;
import com.fairplay.waitlist.dto.MyWaitlistListResponse;
import com.fairplay.waitlist.dto.WaitlistResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/** 대기 API는 경로의 앞부분이 서로 달라서 클래스가 아니라 메서드에 전체 경로를 적는다. */
@RestController
@RequiredArgsConstructor
public class WaitlistController {

  private final WaitlistService waitlistService;
  private final MyWaitlistService myWaitlistService;

  /** POST /api/slots/{slotId}/waitlist — 대기 등록 (docs/api-spec.md 7번). */
  @PostMapping("/api/slots/{slotId}/waitlist")
  public ResponseEntity<ApiResponse<WaitlistResponse>> register(
      @AuthenticationPrincipal LoginUser user, @PathVariable Long slotId) {
    if (user == null) {
      throw new BusinessException(ErrorCode.UNAUTHORIZED);
    }
    WaitlistResponse response = waitlistService.register(user.userId(), slotId);
    return ResponseEntity.status(HttpStatus.CREATED).body(ApiResponse.ok(response));
  }

  /** DELETE /api/waitlists/{waitlistId} — 대기 취소 (docs/api-spec.md 7번). 204는 본문이 없다 (공통 규칙). */
  @DeleteMapping("/api/waitlists/{waitlistId}")
  @ResponseStatus(HttpStatus.NO_CONTENT)
  public void cancel(@AuthenticationPrincipal LoginUser user, @PathVariable Long waitlistId) {
    if (user == null) {
      throw new BusinessException(ErrorCode.UNAUTHORIZED);
    }
    waitlistService.cancel(user.userId(), waitlistId);
  }

  /** GET /api/me/waitlists — 내 대기 · 순번 (docs/api-spec.md 7번). */
  @GetMapping("/api/me/waitlists")
  public ApiResponse<MyWaitlistListResponse> getMyWaitlists(
      @AuthenticationPrincipal LoginUser user) {
    if (user == null) {
      throw new BusinessException(ErrorCode.UNAUTHORIZED);
    }
    return ApiResponse.ok(myWaitlistService.getMyWaitlists(user.userId()));
  }
}
