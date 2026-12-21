package com.fairplay.user;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import com.fairplay.TestcontainersConfiguration;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.web.servlet.MockMvc;

@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
class LoginIntegrationTest {
  @Autowired MockMvc mvc;

  @Test
  @org.junit.jupiter.api.DisplayName("가입과 로그인 및 로그아웃에서 실제 세션 쿠키와 CSRF 토큰이 동작한다")
  void cookieSessionAndCsrfRoundTrip() throws Exception {
    var bootstrap =
        mvc.perform(get("/api/time")).andExpect(status().isOk()).andReturn().getResponse();
    var token = bootstrap.getCookie("XSRF-TOKEN");
    assertThat(token).isNotNull();
    assertThat(token.isHttpOnly()).isFalse();
    var signup =
        mvc.perform(
                post("/api/auth/signup")
                    .cookie(token)
                    .header("X-XSRF-TOKEN", token.getValue())
                    .contentType("application/json")
                    .content(
                        "{\"email\":\"session-roundtrip@example.com\",\"password\":\"Password123!\",\"passwordConfirm\":\"Password123!\",\"name\":\"test\",\"termsAgreed\":true,\"notifyOptIn\":false}"))
            .andExpect(status().isCreated())
            .andReturn()
            .getResponse();
    var session = signup.getCookie("SESSION");
    var nextToken = signup.getCookie("XSRF-TOKEN");
    assertThat(session).isNotNull();
    assertThat(session.isHttpOnly()).isTrue();
    assertThat(session.getAttribute("SameSite")).isEqualTo("Lax");
    assertThat(nextToken.getValue()).isNotEqualTo(token.getValue());
    mvc.perform(post("/api/auth/logout").cookie(session))
        .andExpect(status().isForbidden())
        .andExpect(jsonPath("$.code").value("FORBIDDEN"));
    mvc.perform(
            post("/api/auth/logout")
                .cookie(session, nextToken)
                .header("X-XSRF-TOKEN", nextToken.getValue()))
        .andExpect(status().isNoContent())
        .andExpect(content().string(""));
    mvc.perform(
            post("/api/reservations")
                .cookie(session, nextToken)
                .header("X-XSRF-TOKEN", nextToken.getValue())
                .contentType("application/json")
                .content("{\"slotId\":1}"))
        .andExpect(status().isUnauthorized())
        .andExpect(jsonPath("$.code").value("UNAUTHORIZED"));
    var login =
        mvc.perform(
                post("/api/auth/login")
                    .cookie(nextToken)
                    .header("X-XSRF-TOKEN", nextToken.getValue())
                    .contentType("application/json")
                    .content(
                        "{\"email\":\"session-roundtrip@example.com\",\"password\":\"Password123!\"}"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.name").value("test"))
            .andReturn()
            .getResponse();
    assertThat(login.getCookie("SESSION")).isNotNull();
  }
}
