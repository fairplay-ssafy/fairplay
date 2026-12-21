package com.fairplay.reservation;

import com.fairplay.global.error.BusinessException;
import com.fairplay.global.error.ErrorCode;
import com.fairplay.global.response.ApiResponse;
import com.fairplay.reservation.dto.CreateReservationRequest;
import com.fairplay.reservation.dto.HoldResult;
import com.fairplay.reservation.dto.ReservationResponse;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.bind.annotation.SessionAttribute;

@RestController
@RequestMapping("/api/reservations")
@RequiredArgsConstructor
public class ReservationController {

  private final ReservationService reservationService;

  /** POST /api/reservations — 선착순 임시 예약. 새로 잡으면 201, 이미 잡은 예약이면 200 (docs/api-spec.md 5번). */
  @PostMapping
  public ResponseEntity<ApiResponse<ReservationResponse>> hold(
      // 임시 방법: 회원가입이 세션에 넣은 userId를 직접 읽는다. #25(로그인 세션)에서 정식 인증으로 교체한다.
      @SessionAttribute(name = "userId", required = false) Long userId,
      @Valid @RequestBody CreateReservationRequest request) {
    if (userId == null) {
      throw new BusinessException(ErrorCode.UNAUTHORIZED);
    }
    HoldResult result = reservationService.hold(userId, request.slotId());
    HttpStatus status = result.created() ? HttpStatus.CREATED : HttpStatus.OK;
    return ResponseEntity.status(status).body(ApiResponse.ok(result.reservation()));
  }
}
