package com.fairplay.user;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fairplay.TestcontainersConfiguration;
import jakarta.servlet.http.Cookie;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.web.servlet.MockMvc;

/** demo가 아닌 profile(기본 local)에서는 시연 계정 API가 없다 (docs/api-spec.md 1번 "profile 전용"). */
@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
class DemoApiDisabledIntegrationTest {

  @Autowired MockMvc mvc;

  @Test
  @DisplayName("demo profile이 아니면 시연 계정 목록은 404 NOT_FOUND다")
  void listIsNotFound() throws Exception {
    mvc.perform(get("/api/demo/users"))
        .andExpect(status().isNotFound())
        .andExpect(jsonPath("$.code").value("NOT_FOUND"));
  }

  @Test
  @DisplayName("demo profile이 아니면 CSRF 토큰을 갖춘 시연 계정 전환도 404 NOT_FOUND다")
  void loginIsNotFound() throws Exception {
    Cookie token = mvc.perform(get("/api/time")).andReturn().getResponse().getCookie("XSRF-TOKEN");

    mvc.perform(post("/api/demo/login/1").cookie(token).header("X-XSRF-TOKEN", token.getValue()))
        .andExpect(status().isNotFound())
        .andExpect(jsonPath("$.code").value("NOT_FOUND"));
  }
}
