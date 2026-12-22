package com.fairplay.facility;

import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.authentication;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fairplay.facility.dto.RuleAnswerResponse;
import com.fairplay.global.config.ClockConfig;
import com.fairplay.global.config.SecurityConfig;
import com.fairplay.global.config.ServerTimeHeaderFilter;
import com.fairplay.global.error.BusinessException;
import com.fairplay.global.error.ErrorCode;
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

@WebMvcTest(RuleController.class)
@Import({ClockConfig.class, ServerTimeHeaderFilter.class, SecurityConfig.class, SessionLogin.class})
class RuleControllerTest {

  @Autowired MockMvc mockMvc;
  @MockitoBean RuleService ruleService;

  @Test
  @DisplayName("근거를 찾으면 answered·answer·sources만 주고, 질문의 앞뒤 공백은 지워 넘긴다")
  void answered() throws Exception {
    given(ruleService.ask(3L, "주차돼요?"))
        .willReturn(
            new RuleAnswerResponse.Answered(
                "가능해요.", List.of(new RuleAnswerResponse.Source("주차", "주차장을 이용할 수 있습니다"))));

    mockMvc
        .perform(loggedIn(ask("  주차돼요?  ")))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.code").value("OK"))
        .andExpect(jsonPath("$.data.length()").value(3))
        .andExpect(jsonPath("$.data.answered").value(true))
        .andExpect(jsonPath("$.data.answer").value("가능해요."))
        .andExpect(jsonPath("$.data.sources[0].title").value("주차"))
        .andExpect(jsonPath("$.data.sources[0].excerpt").value("주차장을 이용할 수 있습니다"));
  }

  @Test
  @DisplayName("근거가 없으면 answer는 null, sources는 빈 배열이고 phone 키가 있다")
  void unanswered() throws Exception {
    given(ruleService.ask(3L, "주차돼요?"))
        .willReturn(new RuleAnswerResponse.Unanswered((String) null));

    mockMvc
        .perform(loggedIn(ask("주차돼요?")))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.data.length()").value(4))
        .andExpect(jsonPath("$.data.answered").value(false))
        .andExpect(jsonPath("$.data.answer").value((Object) null))
        .andExpect(jsonPath("$.data.sources.length()").value(0))
        .andExpect(jsonPath("$.data.phone").value((Object) null));
  }

  @Test
  @DisplayName("로그인하지 않았으면 401 UNAUTHORIZED이고 서비스를 부르지 않는다")
  void requiresLogin() throws Exception {
    mockMvc
        .perform(ask("주차돼요?").with(csrf()))
        .andExpect(status().isUnauthorized())
        .andExpect(jsonPath("$.code").value("UNAUTHORIZED"));

    verifyNoInteractions(ruleService);
  }

  @Test
  @DisplayName("질문이 공백뿐이거나 201자면 400 INVALID_INPUT이다")
  void rejectsInvalidQuestion() throws Exception {
    for (String question : List.of("   ", "가".repeat(201))) {
      mockMvc
          .perform(loggedIn(ask(question)))
          .andExpect(status().isBadRequest())
          .andExpect(jsonPath("$.code").value("INVALID_INPUT"))
          .andExpect(jsonPath("$.data.fields[0].field").value("question"));
    }

    verifyNoInteractions(ruleService);
  }

  @Test
  @DisplayName("앞뒤 공백을 빼고 200자면 받는다")
  void acceptsMaxLength() throws Exception {
    String question = "가".repeat(200);
    given(ruleService.ask(3L, question)).willReturn(new RuleAnswerResponse.Unanswered("02-000"));

    mockMvc.perform(loggedIn(ask(" " + question + " "))).andExpect(status().isOk());

    verify(ruleService).ask(3L, question);
  }

  @Test
  @DisplayName("LLM 호출이 실패하면 500 INTERNAL_ERROR다")
  void llmFailure() throws Exception {
    given(ruleService.ask(3L, "주차돼요?")).willThrow(new BusinessException(ErrorCode.INTERNAL_ERROR));

    mockMvc
        .perform(loggedIn(ask("주차돼요?")))
        .andExpect(status().isInternalServerError())
        .andExpect(jsonPath("$.code").value("INTERNAL_ERROR"));
  }

  private static MockHttpServletRequestBuilder ask(String question) {
    return post("/api/facilities/3/rules/ask")
        .contentType(MediaType.APPLICATION_JSON)
        .content("{\"question\":\"" + question + "\"}");
  }

  private static MockHttpServletRequestBuilder loggedIn(MockHttpServletRequestBuilder request) {
    return request
        .with(csrf())
        .with(
            authentication(
                UsernamePasswordAuthenticationToken.authenticated(
                    new LoginUser(17L), null, List.of())));
  }
}
