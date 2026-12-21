package com.fairplay.global.time;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fairplay.global.config.ClockConfig;
import com.fairplay.global.config.ServerTimeHeaderFilter;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.web.servlet.MockMvc;

@WebMvcTest(TimeController.class)
@Import({
  ClockConfig.class,
  ServerTimeHeaderFilter.class,
  com.fairplay.global.config.SecurityConfig.class,
  com.fairplay.user.SessionLogin.class
})
class TimeControllerTest {

  @Autowired MockMvc mockMvc;

  @Test
  @DisplayName("서버 시각을 요청하면 ApiResponse로 감싼 serverTime과 X-Server-Time 헤더를 준다")
  void getServerTime() throws Exception {
    mockMvc
        .perform(get("/api/time"))
        .andExpect(status().isOk())
        .andExpect(header().exists(ServerTimeHeaderFilter.HEADER))
        .andExpect(jsonPath("$.code").value("OK"))
        .andExpect(jsonPath("$.message").doesNotExist())
        .andExpect(jsonPath("$.data.serverTime").exists());
  }

  @Test
  @DisplayName("없는 경로를 요청하면 404 NOT_FOUND를 ApiResponse로 준다")
  void notFound() throws Exception {
    mockMvc
        .perform(
            get("/api/does-not-exist")
                .with(
                    org.springframework.security.test.web.servlet.request
                        .SecurityMockMvcRequestPostProcessors.user("test")))
        .andExpect(status().isNotFound())
        .andExpect(jsonPath("$.code").value("NOT_FOUND"))
        .andExpect(jsonPath("$.message").value("찾을 수 없어요"));
  }
}
