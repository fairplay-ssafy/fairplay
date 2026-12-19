package com.fairplay.user.dto;

import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

public record SignupRequest(
    @NotBlank(message = "이메일을 입력해 주세요")
        @Email(message = "이메일 형식을 확인해 주세요")
        @Size(max = 255, message = "이메일은 255자 이하여야 해요")
        String email,
    String password,
    String passwordConfirm,
    @NotBlank(message = "이름을 입력해 주세요") @Size(max = 50, message = "이름은 50자 이하여야 해요") String name,
    @AssertTrue(message = "약관에 동의해 주세요") boolean termsAgreed,
    boolean notifyOptIn) {

  @Override
  public String toString() {
    return "SignupRequest[redacted]";
  }
}
