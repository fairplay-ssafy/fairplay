package com.fairplay.notification;

import com.fairplay.global.error.BusinessException;
import com.fairplay.global.error.ErrorCode;
import com.fairplay.global.error.InvalidInputData;
import com.fairplay.global.error.InvalidInputData.FieldMessage;
import com.fairplay.global.response.ApiResponse;
import com.fairplay.notification.dto.NotificationListResponse;
import com.fairplay.user.LoginUser;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/** 알림 API는 경로의 앞부분이 서로 달라서 클래스가 아니라 메서드에 전체 경로를 적는다. */
@RestController
@RequiredArgsConstructor
public class NotificationController {

  private final NotificationService notificationService;

  /**
   * GET /api/me/notifications?after={id} — 목록 · 안 읽은 수 (docs/api-spec.md 8번).
   *
   * <p>after는 문자열로 받아 직접 검사한다. 숫자가 아니면 400 INVALID_INPUT(fields: after), 없거나 빈 값이면 전체를 준다.
   */
  @GetMapping("/api/me/notifications")
  public ApiResponse<NotificationListResponse> getMyNotifications(
      @AuthenticationPrincipal LoginUser user, @RequestParam(required = false) String after) {
    if (user == null) {
      throw new BusinessException(ErrorCode.UNAUTHORIZED);
    }
    return ApiResponse.ok(notificationService.getMyNotifications(user.userId(), parseAfter(after)));
  }

  /** PATCH /api/notifications/{notificationId}/read — 읽음 처리. 이미 읽었어도 204, 본문 없음. */
  @PatchMapping("/api/notifications/{notificationId}/read")
  @ResponseStatus(HttpStatus.NO_CONTENT)
  public void read(@AuthenticationPrincipal LoginUser user, @PathVariable Long notificationId) {
    if (user == null) {
      throw new BusinessException(ErrorCode.UNAUTHORIZED);
    }
    notificationService.read(user.userId(), notificationId);
  }

  /** PATCH /api/me/notifications/read-all — 모두 읽음. 바꿀 알림이 없어도 204, 본문 없음. */
  @PatchMapping("/api/me/notifications/read-all")
  @ResponseStatus(HttpStatus.NO_CONTENT)
  public void readAll(@AuthenticationPrincipal LoginUser user) {
    if (user == null) {
      throw new BusinessException(ErrorCode.UNAUTHORIZED);
    }
    notificationService.readAll(user.userId());
  }

  private static Long parseAfter(String after) {
    if (after == null || after.isBlank()) {
      return null;
    }
    try {
      return Long.valueOf(after.trim());
    } catch (NumberFormatException e) {
      throw new BusinessException(
          ErrorCode.INVALID_INPUT,
          new InvalidInputData(
              List.of(new FieldMessage("after", ErrorCode.INVALID_INPUT.getMessage()))));
    }
  }
}
