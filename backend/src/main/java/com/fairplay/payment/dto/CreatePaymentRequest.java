package com.fairplay.payment.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;

public record CreatePaymentRequest(
    @NotBlank @Pattern(regexp = "APPROVE|FAIL|DELAY", message = "지원하지 않는 결제 시나리오예요")
        String scenario,
    @NotBlank
        @Pattern(
            regexp = "[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}",
            message = "UUID 형식이어야 해요")
        String idempotencyKey) {}
