package com.fairplay.user;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.BDDMockito.given;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import com.fairplay.global.config.SecurityConfig;
import com.fairplay.global.error.*;
import com.fairplay.user.dto.*;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.web.bind.annotation.*;

@WebMvcTest({AuthController.class, LoginSecurityTest.OwnerController.class})
@Import({
  com.fairplay.global.config.ClockConfig.class,
  SecurityConfig.class,
  SessionLogin.class,
  LoginSecurityTest.OwnerController.class
})
class LoginSecurityTest {
  @Autowired MockMvc mvc;
  @MockitoBean UserService users;

  @RestController
  static class OwnerController {
    @GetMapping("/test-owner/{id}")
    public void own(
        @PathVariable Long id,
        @org.springframework.security.core.annotation.AuthenticationPrincipal LoginUser user) {
      if (!id.equals(user.userId())) throw new BusinessException(ErrorCode.FORBIDDEN);
    }
  }

  @Test
  @org.junit.jupiter.api.DisplayName("로그인하면 새 세션으로 인증하고 로그아웃하면 무효화한다")
  void loginRotatesSessionAndLogoutInvalidates() throws Exception {
    given(users.login(new LoginRequest("a@b.com", "secret")))
        .willReturn(new LoginResponse(7L, "name"));
    var previous = new MockHttpSession();
    previous.setAttribute("old", "value");
    var result =
        mvc.perform(
                post("/api/auth/login")
                    .session(previous)
                    .with(csrf())
                    .contentType("application/json")
                    .content("{\"email\":\"a@b.com\",\"password\":\"secret\"}"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.userId").value(7))
            .andReturn();
    assertThat(previous.isInvalid()).isTrue();
    var session = (MockHttpSession) result.getRequest().getSession(false);
    assertThat(session.getId()).isNotEqualTo(previous.getId());
    assertThat(
            ((LoginUser)
                    ((SecurityContext) session.getAttribute("SPRING_SECURITY_CONTEXT"))
                        .getAuthentication()
                        .getPrincipal())
                .userId())
        .isEqualTo(7L);
    mvc.perform(get("/test-owner/7").session(session)).andExpect(status().isOk());
    mvc.perform(get("/test-owner/8").session(session))
        .andExpect(status().isForbidden())
        .andExpect(jsonPath("$.code").value("FORBIDDEN"));
    mvc.perform(post("/api/auth/logout").session(session).with(csrf()))
        .andExpect(status().isNoContent())
        .andExpect(content().string(""));
    assertThat(session.isInvalid()).isTrue();
  }

  @Test
  @org.junit.jupiter.api.DisplayName("보호 API에 세션이 없으면 401 JSON을 반환한다")
  void protectedApiWithoutSessionReturnsJson() throws Exception {
    mvc.perform(get("/test-owner/7"))
        .andExpect(status().isUnauthorized())
        .andExpect(jsonPath("$.code").value("UNAUTHORIZED"));
    mvc.perform(post("/api/reservations"))
        .andExpect(status().isUnauthorized())
        .andExpect(jsonPath("$.code").value("UNAUTHORIZED"));
  }

  @Test
  @org.junit.jupiter.api.DisplayName("공개 로그인도 CSRF 토큰이 없으면 차단한다")
  void csrfRequiredEvenForPublicLogin() throws Exception {
    mvc.perform(post("/api/auth/login").contentType("application/json").content("{}"))
        .andExpect(status().isUnauthorized());
  }

  @Test
  @org.junit.jupiter.api.DisplayName("로그인 정보가 틀리면 LOGIN_FAILED를 반환한다")
  void invalidCredentialsAreUnified() throws Exception {
    given(users.login(new LoginRequest("a@b.com", "wrong")))
        .willThrow(new BusinessException(ErrorCode.LOGIN_FAILED));
    mvc.perform(
            post("/api/auth/login")
                .with(csrf())
                .contentType("application/json")
                .content("{\"email\":\"a@b.com\",\"password\":\"wrong\"}"))
        .andExpect(status().isUnauthorized())
        .andExpect(jsonPath("$.code").value("LOGIN_FAILED"));
  }
}
