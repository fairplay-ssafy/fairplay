package com.fairplay.payment;

import com.fairplay.global.response.ApiResponse;
import com.fairplay.payment.dto.*;
import com.fairplay.user.LoginUser;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

@RestController
@RequiredArgsConstructor
public class PaymentController {
  private final PaymentService paymentService;
  private final PaymentQueryService query;

  @GetMapping("/api/payments/{paymentId}")
  public ApiResponse<PaymentDetailResponse> get(
      @AuthenticationPrincipal LoginUser user, @PathVariable Long paymentId) {
    return ApiResponse.ok(query.get(user.userId(), paymentId));
  }

  @PostMapping("/api/reservations/{reservationId}/payments")
  public org.springframework.http.ResponseEntity<ApiResponse<PaymentResponse>> create(
      @AuthenticationPrincipal LoginUser user,
      @PathVariable Long reservationId,
      @Valid @RequestBody CreatePaymentRequest request) {
    var response = paymentService.pay(user.userId(), reservationId, request);
    return org.springframework.http.ResponseEntity.status(
            response.status() == com.fairplay.payment.domain.PaymentStatus.PENDING ? 202 : 200)
        .body(ApiResponse.ok(response));
  }
}
