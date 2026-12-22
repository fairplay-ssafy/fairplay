package com.fairplay.user;

import com.fairplay.global.error.BusinessException;
import com.fairplay.global.error.ErrorCode;
import com.fairplay.global.error.InvalidInputData;
import com.fairplay.global.error.InvalidInputData.FieldMessage;
import com.fairplay.global.response.ApiResponse;
import com.fairplay.user.dto.MeResponse;
import com.fairplay.user.dto.MeUpdateRequest;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/me")
@RequiredArgsConstructor
public class MeController {

  private final MeService meService;

  /** GET /api/me — 내 정보 (docs/api-spec.md 3번). */
  @GetMapping
  public ApiResponse<MeResponse> getMe(@AuthenticationPrincipal LoginUser user) {
    if (user == null) {
      throw new BusinessException(ErrorCode.UNAUTHORIZED);
    }
    return ApiResponse.ok(meService.getMe(user.userId()));
  }

  /** PATCH /api/me — 알림 수신 동의 변경 (docs/api-spec.md 3번). */
  @PatchMapping
  public ApiResponse<MeResponse> updateMe(
      @AuthenticationPrincipal LoginUser user, @RequestBody MeUpdateRequest request) {
    if (user == null) {
      throw new BusinessException(ErrorCode.UNAUTHORIZED);
    }
    if (request.notifyOptIn() == null) {
      throw new BusinessException(
          ErrorCode.INVALID_INPUT,
          new InvalidInputData(List.of(new FieldMessage("notifyOptIn", "알림 수신 동의 여부를 보내 주세요"))));
    }
    return ApiResponse.ok(meService.updateNotifyOptIn(user.userId(), request.notifyOptIn()));
  }
}
