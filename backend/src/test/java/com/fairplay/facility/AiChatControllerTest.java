package com.fairplay.facility;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.authentication;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fairplay.facility.dto.AiChatResponse;
import com.fairplay.global.config.ClockConfig;
import com.fairplay.global.config.SecurityConfig;
import com.fairplay.global.config.ServerTimeHeaderFilter;
import com.fairplay.user.LoginUser;
import com.fairplay.user.SessionLogin;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

@WebMvcTest(AiChatController.class)
@Import({ClockConfig.class, ServerTimeHeaderFilter.class, SecurityConfig.class, SessionLogin.class})
class AiChatControllerTest {

  @Autowired MockMvc mockMvc;
  @MockitoBean AiChatService aiChatService;

  @Test
  @DisplayName("안내 응답은 쓰지 않는 값이 null이고 목록은 빈 배열이다")
  void notice() throws Exception {
    given(aiChatService.chat(any(), any()))
        .willReturn(AiChatResponse.notice("안내", null, List.of()));

    mockMvc
        .perform(loggedIn(chat("{\"message\":\"안녕\"}")))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.data.type").value("NOTICE"))
        .andExpect(jsonPath("$.data.message").value("안내"))
        .andExpect(jsonPath("$.data.search").value((Object) null))
        .andExpect(jsonPath("$.data.rule").value((Object) null))
        .andExpect(jsonPath("$.data.items.length()").value(0))
        .andExpect(jsonPath("$.data.choices.length()").value(0));
  }

  @Test
  @DisplayName("로그인하지 않았으면 401 UNAUTHORIZED다")
  void requiresLogin() throws Exception {
    mockMvc
        .perform(chat("{\"message\":\"안녕\"}").with(csrf()))
        .andExpect(status().isUnauthorized())
        .andExpect(jsonPath("$.code").value("UNAUTHORIZED"));

    verifyNoInteractions(aiChatService);
  }

  @Test
  @DisplayName("메시지·좌표·history가 규칙에 어긋나면 400 INVALID_INPUT이다")
  void rejectsInvalidInput() throws Exception {
    String turn = "{\"role\":\"user\",\"content\":\"a\"}";
    for (String body :
        List.of(
            "{\"message\":\"   \"}",
            "{\"message\":\"" + "가".repeat(201) + "\"}",
            "{\"message\":\"a\",\"lat\":91,\"lng\":127}",
            "{\"message\":\"a\",\"history\":[{\"role\":\"system\",\"content\":\"a\"}]}",
            "{\"message\":\"a\",\"history\":[" + (turn + ",").repeat(6) + turn + "]}")) {
      mockMvc
          .perform(loggedIn(chat(body)))
          .andExpect(status().isBadRequest())
          .andExpect(jsonPath("$.code").value("INVALID_INPUT"));
    }
    verifyNoInteractions(aiChatService);
  }

  private static MockHttpServletRequestBuilder chat(String body) {
    return post("/api/ai/chat").contentType(MediaType.APPLICATION_JSON).content(body);
  }

  private static MockHttpServletRequestBuilder loggedIn(MockHttpServletRequestBuilder request) {
    LoginUser user = new LoginUser(1L);
    return request
        .with(authentication(new UsernamePasswordAuthenticationToken(user, null, List.of())))
        .with(csrf());
  }
}
