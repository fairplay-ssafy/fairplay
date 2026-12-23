package com.fairplay.user;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fairplay.TestcontainersConfiguration;
import jakarta.servlet.http.Cookie;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

/** demo profile의 시연 계정 목록·전환 (docs/api-spec.md 3번 "시연 계정"). 시연 계정 10명은 기동 시 DemoSeeder가 적재한다. */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("demo")
@Import(TestcontainersConfiguration.class)
class DemoLoginIntegrationTest {

  private static final String GENERAL_EMAIL = "demo-login-general@example.com";
  private static final String WITHDRAWN_EMAIL = "demo-login-withdrawn@demo.fairplay";

  @Autowired MockMvc mvc;
  @Autowired JdbcTemplate jdbc;

  @AfterEach
  void cleanUp() {
    jdbc.update("DELETE FROM users WHERE email IN (?, ?)", GENERAL_EMAIL, WITHDRAWN_EMAIL);
  }

  @Test
  @DisplayName("목록은 로그인 없이 is_demo이면서 ACTIVE인 계정만 id 순으로 준다")
  void listsActiveDemoUsersInIdOrder() throws Exception {
    insertUser(GENERAL_EMAIL, false, "ACTIVE");
    insertUser(WITHDRAWN_EMAIL, true, "WITHDRAWN");
    List<Integer> expected =
        jdbc.queryForList(
            "SELECT id FROM users WHERE is_demo AND status = 'ACTIVE' ORDER BY id", Integer.class);
    assertThat(expected).hasSize(10);

    mvc.perform(get("/api/demo/users"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.code").value("OK"))
        .andExpect(jsonPath("$.data.items.length()").value(10))
        .andExpect(jsonPath("$.data.items[*].userId").value(expected))
        .andExpect(jsonPath("$.data.items[0].name").value("김민수"))
        .andExpect(jsonPath("$.data.items[0].email").value("minsu@demo.fairplay"))
        .andExpect(jsonPath("$.data.items[?(@.email == '%s')]", GENERAL_EMAIL).isEmpty())
        .andExpect(jsonPath("$.data.items[?(@.email == '%s')]", WITHDRAWN_EMAIL).isEmpty());
  }

  @Test
  @DisplayName("시연 계정으로 전환하면 세션과 CSRF 토큰이 바뀌고 이전 세션은 401이 된다")
  void switchesSessionWithoutPassword() throws Exception {
    long minsu = demoUserId("minsu@demo.fairplay");
    long jieun = demoUserId("jieun@demo.fairplay");
    Cookie token = csrfToken();

    MockHttpServletResponse first =
        mvc.perform(
                post("/api/demo/login/{userId}", minsu)
                    .cookie(token)
                    .header("X-XSRF-TOKEN", token.getValue()))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.userId").value(minsu))
            .andExpect(jsonPath("$.data.name").value("김민수"))
            .andReturn()
            .getResponse();
    Cookie firstSession = first.getCookie("SESSION");
    Cookie firstToken = first.getCookie("XSRF-TOKEN");
    assertThat(firstSession).isNotNull();
    assertThat(firstSession.isHttpOnly()).isTrue();
    assertThat(firstToken).isNotNull();
    assertThat(firstToken.getValue()).isNotEqualTo(token.getValue());
    mvc.perform(get("/api/me").cookie(firstSession))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.data.userId").value(minsu))
        .andExpect(jsonPath("$.data.isDemo").value(true));

    MockHttpServletResponse second =
        mvc.perform(
                post("/api/demo/login/{userId}", jieun)
                    .cookie(firstSession, firstToken)
                    .header("X-XSRF-TOKEN", firstToken.getValue()))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.userId").value(jieun))
            .andExpect(jsonPath("$.data.name").value("박지은"))
            .andReturn()
            .getResponse();
    Cookie secondSession = second.getCookie("SESSION");
    assertThat(secondSession).isNotNull();
    assertThat(secondSession.getValue()).isNotEqualTo(firstSession.getValue());

    mvc.perform(get("/api/me").cookie(firstSession))
        .andExpect(status().isUnauthorized())
        .andExpect(jsonPath("$.code").value("UNAUTHORIZED"));
    mvc.perform(get("/api/me").cookie(secondSession))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.data.userId").value(jieun));
  }

  @Test
  @DisplayName("일반 계정·탈퇴한 시연 계정·없는 id로 전환하면 404 NOT_FOUND이고 세션을 만들지 않는다")
  void rejectsNonDemoTargets() throws Exception {
    long general = insertUser(GENERAL_EMAIL, false, "ACTIVE");
    long withdrawn = insertUser(WITHDRAWN_EMAIL, true, "WITHDRAWN");
    long missing = jdbc.queryForObject("SELECT COALESCE(MAX(id), 0) + 1000 FROM users", Long.class);
    Cookie token = csrfToken();

    for (long userId : new long[] {general, withdrawn, missing}) {
      MockHttpServletResponse response =
          mvc.perform(
                  post("/api/demo/login/{userId}", userId)
                      .cookie(token)
                      .header("X-XSRF-TOKEN", token.getValue()))
              .andExpect(status().isNotFound())
              .andExpect(jsonPath("$.code").value("NOT_FOUND"))
              .andExpect(jsonPath("$.data").doesNotExist())
              .andReturn()
              .getResponse();
      assertThat(response.getCookie("SESSION")).isNull();
    }
  }

  @Test
  @DisplayName("CSRF 토큰 없이 전환하면 비로그인 상태라 401 UNAUTHORIZED다")
  void requiresCsrfToken() throws Exception {
    long minsu = demoUserId("minsu@demo.fairplay");

    MockHttpServletResponse response =
        mvc.perform(post("/api/demo/login/{userId}", minsu))
            .andExpect(status().isUnauthorized())
            .andExpect(jsonPath("$.code").value("UNAUTHORIZED"))
            .andReturn()
            .getResponse();
    assertThat(response.getCookie("SESSION")).isNull();
  }

  private Cookie csrfToken() throws Exception {
    Cookie token =
        mvc.perform(get("/api/time"))
            .andExpect(status().isOk())
            .andReturn()
            .getResponse()
            .getCookie("XSRF-TOKEN");
    assertThat(token).isNotNull();
    return token;
  }

  private long demoUserId(String email) {
    return jdbc.queryForObject(
        "SELECT id FROM users WHERE email = ? AND is_demo", Long.class, email);
  }

  private long insertUser(String email, boolean demo, String userStatus) {
    jdbc.update(
        """
        INSERT INTO users (email, password_hash, name, is_demo, terms_agreed_at, status)
        VALUES (?, 'unused-hash', '테스트', ?, NOW(6), ?)
        """,
        email,
        demo,
        userStatus);
    return jdbc.queryForObject("SELECT id FROM users WHERE email = ?", Long.class, email);
  }
}
