package com.fairplay.reservation;

import com.fairplay.global.error.BusinessException;
import com.fairplay.global.error.ErrorCode;
import com.fairplay.global.response.ApiResponse;
import com.fairplay.reservation.dto.ActiveReservationListResponse;
import com.fairplay.reservation.dto.MyReservationDetailResponse;
import com.fairplay.reservation.dto.MyReservationListResponse;
import com.fairplay.reservation.dto.ReservationTab;
import com.fairplay.user.LoginUser;
import lombok.RequiredArgsConstructor;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/me/reservations")
@RequiredArgsConstructor
public class MyReservationController {

  private final MyReservationService myReservationService;

  /**
   * GET /api/me/reservations?tab=upcoming|past — 내 예약 목록 (docs/api-spec.md 6번).
   *
   * <p>tab은 문자열로 받아 {@link ReservationTab#from}이 검사한다. enum이나 필수 파라미터로 받으면 잘못된 값이 400이 아니라 500이 된다.
   */
  @GetMapping
  public ApiResponse<MyReservationListResponse> getMyReservations(
      @AuthenticationPrincipal LoginUser user, @RequestParam(required = false) String tab) {
    if (user == null) {
      throw new BusinessException(ErrorCode.UNAUTHORIZED);
    }
    return ApiResponse.ok(
        myReservationService.getMyReservations(user.userId(), ReservationTab.from(tab)));
  }

  /** GET /api/me/reservations/active — 홈 결제 필요 카드 (docs/api-spec.md 6번). */
  @GetMapping("/active")
  public ApiResponse<ActiveReservationListResponse> getActiveReservations(
      @AuthenticationPrincipal LoginUser user) {
    if (user == null) {
      throw new BusinessException(ErrorCode.UNAUTHORIZED);
    }
    return ApiResponse.ok(myReservationService.getActiveReservations(user.userId()));
  }

  /** GET /api/me/reservations/{reservationId} — 내 예약 상세 (docs/api-spec.md 6번). */
  @GetMapping("/{reservationId}")
  public ApiResponse<MyReservationDetailResponse> getMyReservation(
      @AuthenticationPrincipal LoginUser user, @PathVariable Long reservationId) {
    if (user == null) {
      throw new BusinessException(ErrorCode.UNAUTHORIZED);
    }
    return ApiResponse.ok(myReservationService.getMyReservation(user.userId(), reservationId));
  }
}
