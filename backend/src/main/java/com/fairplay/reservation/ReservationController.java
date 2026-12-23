package com.fairplay.reservation;

import com.fairplay.global.error.BusinessException;
import com.fairplay.global.error.ErrorCode;
import com.fairplay.global.response.ApiResponse;
import com.fairplay.reservation.dto.AbandonReservationResponse;
import com.fairplay.reservation.dto.CancelReservationResponse;
import com.fairplay.reservation.dto.CreateReservationRequest;
import com.fairplay.reservation.dto.HoldResult;
import com.fairplay.reservation.dto.ReservationResponse;
import com.fairplay.user.LoginUser;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/reservations")
@RequiredArgsConstructor
public class ReservationController {

  private final ReservationService reservationService;

  /** POST /api/reservations — 선착순 임시 예약. 새로 잡으면 201, 이미 잡은 예약이면 200 (docs/api-spec.md 5번). */
  @PostMapping
  public ResponseEntity<ApiResponse<ReservationResponse>> hold(
      @org.springframework.security.core.annotation.AuthenticationPrincipal
          com.fairplay.user.LoginUser user,
      @Valid @RequestBody CreateReservationRequest request) {
    if (user == null) {
      throw new BusinessException(ErrorCode.UNAUTHORIZED);
    }
    HoldResult result = reservationService.hold(user.userId(), request.slotId());
    HttpStatus status = result.created() ? HttpStatus.CREATED : HttpStatus.OK;
    return ResponseEntity.status(status).body(ApiResponse.ok(result.reservation()));
  }

  /**
   * POST /api/reservations/{reservationId}/abandon — 임시 예약 포기·배정 포기 (docs/api-spec.md 5번). 본문이 없다.
   */
  @PostMapping("/{reservationId}/abandon")
  public ApiResponse<AbandonReservationResponse> abandon(
      @AuthenticationPrincipal LoginUser user, @PathVariable Long reservationId) {
    if (user == null) {
      throw new BusinessException(ErrorCode.UNAUTHORIZED);
    }
    return ApiResponse.ok(reservationService.abandon(user.userId(), reservationId));
  }

  /** POST /api/reservations/{reservationId}/cancel — 확정 예약 취소 + 모의 환불 (docs/api-spec.md 5번). 본문이 없다. */
  @PostMapping("/{reservationId}/cancel")
  public ApiResponse<CancelReservationResponse> cancel(
      @AuthenticationPrincipal LoginUser user, @PathVariable Long reservationId) {
    if (user == null) {
      throw new BusinessException(ErrorCode.UNAUTHORIZED);
    }
    return ApiResponse.ok(reservationService.cancel(user.userId(), reservationId));
  }

  /**
   * POST /api/reservations/{reservationId}/confirm — 무료 승계 예약 수락 (docs/api-spec.md 5번). 본문이 없다. 이미 수락한
   * 예약이면 같은 예약을 200으로 준다.
   */
  @PostMapping("/{reservationId}/confirm")
  public ApiResponse<ReservationResponse> confirm(
      @AuthenticationPrincipal LoginUser user, @PathVariable Long reservationId) {
    if (user == null) {
      throw new BusinessException(ErrorCode.UNAUTHORIZED);
    }
    return ApiResponse.ok(reservationService.confirmFreeSuccession(user.userId(), reservationId));
  }
}
