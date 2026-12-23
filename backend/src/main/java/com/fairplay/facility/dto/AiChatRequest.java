package com.fairplay.facility.dto;

import jakarta.validation.Valid;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.util.List;

/** POST /api/ai/chat 요청 (docs/api-spec.md). message 길이는 앞뒤 공백을 뺀 값으로 센다. */
public record AiChatRequest(
    @NotBlank(message = "질문을 입력해 주세요") @Size(max = 200, message = "질문은 200자까지 입력할 수 있어요")
        String message,
    Long facilityId,
    @DecimalMin("-90") @DecimalMax("90") Double lat,
    @DecimalMin("-180") @DecimalMax("180") Double lng,
    @Size(max = 6) List<@NotNull @Valid Turn> history) {

  public AiChatRequest {
    message = message == null ? null : message.strip();
    history = history == null ? List.of() : history;
  }

  public record Turn(
      @NotNull @Pattern(regexp = "user|assistant") String role,
      @NotNull @Size(max = 500) String content) {}
}
