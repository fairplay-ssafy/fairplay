package com.fairplay.favorite;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fairplay.TestcontainersConfiguration;
import jakarta.servlet.http.Cookie;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;

/** 로그인은 실제 회원가입 세션, CSRF는 XSRF-TOKEN 쿠키와 헤더로 보낸다 (backend/AGENTS.md 테스트). */
@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
class FavoriteIntegrationTest {

  private static final String EMAIL_PREFIX = "favorite-";
  private static final String EMAIL = EMAIL_PREFIX + "user@example.com";

  /** 동시 요청은 한 번으로는 겹치지 않을 수 있어 반복한다. */
  private static final int ROUNDS = 20;

  @Autowired FavoriteService favoriteService;
  @Autowired MockMvc mockMvc;
  @Autowired JdbcTemplate jdbcTemplate;

  private int sequence;

  @BeforeEach
  void setUp() {
    cleanUp();
  }

  /** favorite이 users·facility를 참조하므로, 컨텍스트를 함께 쓰는 다른 테스트가 지울 수 있게 남기지 않는다. */
  @AfterEach
  void cleanUp() {
    for (String table : List.of("favorite", "facility")) {
      jdbcTemplate.update("DELETE FROM " + table);
    }
    jdbcTemplate.update(
        "DELETE FROM event_log WHERE user_id IN "
            + "(SELECT id FROM users WHERE email LIKE '"
            + EMAIL_PREFIX
            + "%')");
    jdbcTemplate.update("DELETE FROM users WHERE email LIKE '" + EMAIL_PREFIX + "%'");
  }

  @Test
  @DisplayName("PUT을 두 번 해도 둘 다 204이고 본문이 없으며 ACTIVE 행은 1개다")
  void addsIdempotently() throws Exception {
    Long facilityId = insertFacility("ACTIVE");
    Cookie session = signUp();

    for (int i = 0; i < 2; i++) {
      request(HttpMethod.PUT, facilityId, session)
          .andExpect(status().isNoContent())
          .andExpect(content().string(""));
    }

    assertThat(statuses(facilityId)).containsExactly("ACTIVE");
  }

  @Test
  @DisplayName("DELETE하면 행을 지우지 않고 INACTIVE로 두고, 다시 DELETE해도 204이며, PUT하면 같은 행이 ACTIVE가 된다")
  void deactivatesAndReactivates() throws Exception {
    Long facilityId = insertFacility("ACTIVE");
    Cookie session = signUp();
    request(HttpMethod.PUT, facilityId, session).andExpect(status().isNoContent());
    Long favoriteId = jdbcTemplate.queryForObject("SELECT id FROM favorite", Long.class);

    for (int i = 0; i < 2; i++) {
      request(HttpMethod.DELETE, facilityId, session)
          .andExpect(status().isNoContent())
          .andExpect(content().string(""));
      assertThat(statuses(facilityId)).containsExactly("INACTIVE");
    }
    request(HttpMethod.PUT, facilityId, session).andExpect(status().isNoContent());

    assertThat(statuses(facilityId)).containsExactly("ACTIVE");
    assertThat(jdbcTemplate.queryForObject("SELECT id FROM favorite", Long.class))
        .isEqualTo(favoriteId);
  }

  @Test
  @DisplayName("DELETE는 본인 즐겨찾기만 해제한다")
  void removesOnlyOwnFavorite() throws Exception {
    Long facilityId = insertFacility("ACTIVE");
    Long otherId = insertUser();
    favoriteService.add(otherId, facilityId);
    Cookie session = signUp();

    request(HttpMethod.DELETE, facilityId, session).andExpect(status().isNoContent());

    assertThat(statuses(facilityId)).containsExactly("ACTIVE");
  }

  @Test
  @DisplayName("없거나 HIDDEN인 시설은 PUT이면 404 NOT_FOUND이고 행이 생기지 않으며, DELETE면 204다")
  void rejectsMissingFacilityOnlyOnPut() throws Exception {
    Long hidden = insertFacility("HIDDEN");
    Cookie session = signUp();

    for (Long facilityId : List.of(hidden, hidden + 1000)) {
      request(HttpMethod.PUT, facilityId, session)
          .andExpect(status().isNotFound())
          .andExpect(jsonPath("$.code").value("NOT_FOUND"));
      request(HttpMethod.DELETE, facilityId, session).andExpect(status().isNoContent());
    }

    assertThat(jdbcTemplate.queryForObject("SELECT COUNT(*) FROM favorite", Integer.class))
        .isZero();
  }

  @Test
  @DisplayName("로그인하지 않으면 PUT·DELETE 모두 401 UNAUTHORIZED다")
  void requiresLogin() throws Exception {
    Long facilityId = insertFacility("ACTIVE");
    Cookie token = xsrfToken();

    for (HttpMethod method : List.of(HttpMethod.PUT, HttpMethod.DELETE)) {
      mockMvc
          .perform(
              MockMvcRequestBuilders.request(method, "/api/me/favorites/{id}", facilityId)
                  .cookie(token)
                  .header("X-XSRF-TOKEN", token.getValue()))
          .andExpect(status().isUnauthorized())
          .andExpect(jsonPath("$.code").value("UNAUTHORIZED"));
    }
  }

  @Test
  @DisplayName("XSRF 헤더가 없으면 로그인했어도 PUT·DELETE가 403이고 바뀌지 않는다")
  void requiresCsrfToken() throws Exception {
    Long facilityId = insertFacility("ACTIVE");
    Cookie session = signUp();

    mockMvc
        .perform(put("/api/me/favorites/{id}", facilityId).cookie(session))
        .andExpect(status().isForbidden());
    mockMvc
        .perform(delete("/api/me/favorites/{id}", facilityId).cookie(session))
        .andExpect(status().isForbidden());

    assertThat(statuses(facilityId)).isEmpty();
  }

  @Test
  @DisplayName("행이 없을 때 같은 PUT 2건이 동시에 와도 둘 다 성공하고 행은 1개다")
  void addsOnceWhenConcurrentWithoutRow() throws Exception {
    Long facilityId = insertFacility("ACTIVE");
    Long userId = insertUser();

    for (int round = 0; round < ROUNDS; round++) {
      jdbcTemplate.update("DELETE FROM favorite");

      addTwiceConcurrently(userId, facilityId);

      assertThat(statuses(facilityId)).containsExactly("ACTIVE");
    }
  }

  @Test
  @DisplayName("INACTIVE 행이 있을 때 같은 PUT 2건이 동시에 와도 둘 다 성공하고 행은 1개다")
  void reactivatesOnceWhenConcurrent() throws Exception {
    Long facilityId = insertFacility("ACTIVE");
    Long userId = insertUser();
    favoriteService.add(userId, facilityId);

    for (int round = 0; round < ROUNDS; round++) {
      favoriteService.remove(userId, facilityId);

      addTwiceConcurrently(userId, facilityId);

      assertThat(statuses(facilityId)).containsExactly("ACTIVE");
    }
  }

  private void addTwiceConcurrently(Long userId, Long facilityId) throws Exception {
    ExecutorService executor = Executors.newFixedThreadPool(2);
    CountDownLatch start = new CountDownLatch(1);
    try {
      List<Future<?>> results = new ArrayList<>();
      for (int i = 0; i < 2; i++) {
        results.add(
            executor.submit(
                () -> {
                  start.await();
                  favoriteService.add(userId, facilityId);
                  return null;
                }));
      }
      start.countDown();
      for (Future<?> result : results) {
        result.get(10, TimeUnit.SECONDS);
      }
    } finally {
      executor.shutdownNow();
    }
  }

  private ResultActions request(HttpMethod method, Long facilityId, Cookie session)
      throws Exception {
    Cookie token = xsrfToken();
    return mockMvc.perform(
        MockMvcRequestBuilders.request(method, "/api/me/favorites/{id}", facilityId)
            .cookie(session, token)
            .header("X-XSRF-TOKEN", token.getValue()));
  }

  private Cookie xsrfToken() throws Exception {
    Cookie token =
        mockMvc.perform(get("/api/time")).andReturn().getResponse().getCookie("XSRF-TOKEN");
    assertThat(token).isNotNull();
    return token;
  }

  private Cookie signUp() throws Exception {
    Cookie token = xsrfToken();
    Cookie session =
        mockMvc
            .perform(
                post("/api/auth/signup")
                    .cookie(token)
                    .header("X-XSRF-TOKEN", token.getValue())
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(
                        "{\"email\":\""
                            + EMAIL
                            + "\",\"password\":\"Password123!\","
                            + "\"passwordConfirm\":\"Password123!\",\"name\":\"김민수\","
                            + "\"termsAgreed\":true,\"notifyOptIn\":false}"))
            .andExpect(status().isCreated())
            .andReturn()
            .getResponse()
            .getCookie("SESSION");
    assertThat(session).isNotNull();
    return session;
  }

  private List<String> statuses(Long facilityId) {
    return jdbcTemplate.queryForList(
        "SELECT status FROM favorite WHERE facility_id = ?", String.class, facilityId);
  }

  private Long insertFacility(String status) {
    jdbcTemplate.update(
        "INSERT INTO facility (source_key, name, area_name, lat, lng, pay_type, source_updated_at, status) "
            + "VALUES (?, '즐겨찾기 시설', '중구', 37.5521, 127.0321, 'PAID', '2026-12-01', ?)",
        "favorite-test-" + (++sequence),
        status);
    return jdbcTemplate.queryForObject("SELECT MAX(id) FROM facility", Long.class);
  }

  private Long insertUser() {
    jdbcTemplate.update(
        "INSERT INTO users (email, password_hash, name, terms_agreed_at) "
            + "VALUES (?, 'hash', '사용자', NOW(6))",
        EMAIL_PREFIX + (++sequence) + "@example.com");
    return jdbcTemplate.queryForObject("SELECT MAX(id) FROM users", Long.class);
  }
}
