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

  @PostMapping("/api/reservations/{reservationId}/payments")
  public ApiResponse<PaymentResponse> create(
      @AuthenticationPrincipal LoginUser user,
      @PathVariable Long reservationId,
      @Valid @RequestBody CreatePaymentRequest request) {
    return ApiResponse.ok(paymentService.pay(user.userId(), reservationId, request));
  }
}
