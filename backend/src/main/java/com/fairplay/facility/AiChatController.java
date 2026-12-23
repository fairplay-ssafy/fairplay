package com.fairplay.facility;

import com.fairplay.facility.dto.AiChatRequest;
import com.fairplay.facility.dto.AiChatResponse;
import com.fairplay.global.response.ApiResponse;
import com.fairplay.user.LoginUser;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequiredArgsConstructor
public class AiChatController {

  private final AiChatService aiChatService;

  /** POST /api/ai/chat — 대화로 시설 찾기·이용 규정 확인. LLM 호출 비용 때문에 로그인이 필요하다. */
  @PostMapping("/api/ai/chat")
  public ApiResponse<AiChatResponse> chat(
      @AuthenticationPrincipal LoginUser user, @Valid @RequestBody AiChatRequest request) {
    return ApiResponse.ok(aiChatService.chat(user.userId(), request));
  }
}
