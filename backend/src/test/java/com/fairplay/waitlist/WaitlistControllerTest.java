package com.fairplay.waitlist;

import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.authentication;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fairplay.global.config.ClockConfig;
import com.fairplay.global.config.SecurityConfig;
import com.fairplay.global.config.ServerTimeHeaderFilter;
import com.fairplay.global.error.BusinessException;
import com.fairplay.global.error.ErrorCode;
import com.fairplay.user.LoginUser;
import com.fairplay.user.SessionLogin;
import com.fairplay.waitlist.domain.WaitlistStatus;
import com.fairplay.waitlist.dto.WaitlistResponse;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

@WebMvcTest(WaitlistController.class)
@Import({ClockConfig.class, ServerTimeHeaderFilter.class, SecurityConfig.class, SessionLogin.class})
class WaitlistControllerTest {

  private static final Long USER_ID = 17L;
  private static final Long SLOT_ID = 507L;

  @Autowired MockMvc mockMvc;
  @MockitoBean WaitlistService waitlistService;

  @Test
  @DisplayName("등록하면 201과 명세의 필드 4개를 준다")
  void returnsCreated() throws Exception {
    given(waitlistService.register(USER_ID, SLOT_ID))
        .willReturn(new WaitlistResponse(77L, WaitlistStatus.WAITING, 4, 3));

    mockMvc
        .perform(registerRequest().with(login()))
        .andExpect(status().isCreated())
        .andExpect(jsonPath("$.code").value("OK"))
        .andExpect(jsonPath("$.data.length()").value(4))
        .andExpect(jsonPath("$.data.waitlistId").value(77))
        .andExpect(jsonPath("$.data.status").value("WAITING"))
        .andExpect(jsonPath("$.data.rank").value(4))
        .andExpect(jsonPath("$.data.ahead").value(3));
  }

  @ParameterizedTest
  @EnumSource(
      value = ErrorCode.class,
      names = {"SLOT_AVAILABLE", "WAITLIST_DUPLICATE", "WAITLIST_LIMIT_EXCEEDED"})
  @DisplayName("등록 제한에 걸리면 409와 그 코드·문구를 준다")
  void returnsConflict(ErrorCode errorCode) throws Exception {
    given(waitlistService.register(USER_ID, SLOT_ID)).willThrow(new BusinessException(errorCode));

    mockMvc
        .perform(registerRequest().with(login()))
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.code").value(errorCode.name()))
        .andExpect(jsonPath("$.message").value(errorCode.getMessage()));
  }

  @Test
  @DisplayName("로그인하지 않았으면 401 UNAUTHORIZED를 주고 등록을 시도하지 않는다")
  void rejectsWithoutLogin() throws Exception {
    mockMvc
        .perform(registerRequest())
        .andExpect(status().isUnauthorized())
        .andExpect(jsonPath("$.code").value("UNAUTHORIZED"));

    verifyNoInteractions(waitlistService);
  }

  private static MockHttpServletRequestBuilder registerRequest() {
    return post("/api/slots/{slotId}/waitlist", SLOT_ID).with(csrf());
  }

  private static RequestPostProcessor login() {
    return authentication(
        UsernamePasswordAuthenticationToken.authenticated(new LoginUser(USER_ID), null, List.of()));
  }
}
