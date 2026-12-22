package com.fairplay.user;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fairplay.TestcontainersConfiguration;
import jakarta.servlet.http.Cookie;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

/**
 * GET·PATCH /api/me (docs/api-spec.md 3번).
 *
 * <p>커밋된 users 행을 JDBC로 다시 읽어 확인하므로 테스트 메서드에 @Transactional을 붙이지 않는다. CSRF 토큰과 로그인은 {@code
 * csrf()} 대신 실제 흐름(GET /api/time의 XSRF-TOKEN 쿠키, 회원가입 세션)으로 만든다 (backend/AGENTS.md 테스트).
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
class MeIntegrationTest {

  private static final String OWNER_EMAIL = "me-owner@example.com";
  private static final String OTHER_EMAIL = "me-other@example.com";

  @Autowired MockMvc mockMvc;
  @Autowired JdbcTemplate jdbcTemplate;

  @BeforeEach
  void setUp() {
    cleanUp();
  }

  @AfterEach
  void cleanUp() {
    jdbcTemplate.update("DELETE FROM users WHERE email LIKE 'me-%@example.com'");
  }

  @Test
  @DisplayName("로그인하지 않고 GET하면 401 UNAUTHORIZED")
  void getWithoutLoginIsUnauthorized() throws Exception {
    mockMvc
        .perform(get("/api/me"))
        .andExpect(status().isUnauthorized())
        .andExpect(jsonPath("$.code").value("UNAUTHORIZED"));
  }

  @Test
  @DisplayName("로그인하지 않고 CSRF 토큰을 붙여 PATCH하면 401 UNAUTHORIZED")
  void patchWithoutLoginIsUnauthorized() throws Exception {
    Cookie token = xsrfToken();
    mockMvc
        .perform(
            patch("/api/me")
                .cookie(token)
                .header("X-XSRF-TOKEN", token.getValue())
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"notifyOptIn\":false}"))
        .andExpect(status().isUnauthorized())
        .andExpect(jsonPath("$.code").value("UNAUTHORIZED"));
  }

  @Test
  @DisplayName("로그인하고 GET하면 userId·email·name·notifyOptIn·isDemo 5개 필드를 돌려준다")
  void getReturnsFiveFields() throws Exception {
    Login owner = signup(OWNER_EMAIL, "김민수", true);

    mockMvc
        .perform(get("/api/me").cookie(owner.session()))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.code").value("OK"))
        .andExpect(jsonPath("$.data.userId").value(owner.userId()))
        .andExpect(jsonPath("$.data.email").value(OWNER_EMAIL))
        .andExpect(jsonPath("$.data.name").value("김민수"))
        .andExpect(jsonPath("$.data.notifyOptIn").value(true))
        .andExpect(jsonPath("$.data.isDemo").value(false))
        .andExpect(jsonPath("$.data.demo").doesNotExist())
        .andExpect(jsonPath("$.data.length()").value(5));
  }

  @Test
  @DisplayName("시연 계정이면 isDemo가 true로 나간다")
  void getReturnsIsDemoTrue() throws Exception {
    Login owner = signup(OWNER_EMAIL, "김민수", true);
    jdbcTemplate.update("UPDATE users SET is_demo = TRUE WHERE id = ?", owner.userId());

    mockMvc
        .perform(get("/api/me").cookie(owner.session()))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.data.isDemo").value(true));
  }

  @Test
  @DisplayName("PATCH하면 200으로 GET과 같은 형태를 돌려주고 notify_opt_in만 바뀐다")
  void patchChangesOnlyNotifyOptIn() throws Exception {
    Login owner = signup(OWNER_EMAIL, "김민수", true);
    Map<String, Object> before = userRow(owner.userId());

    mockMvc
        .perform(withCsrf(patch("/api/me"), owner).content("{\"notifyOptIn\":false}"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.code").value("OK"))
        .andExpect(jsonPath("$.data.userId").value(owner.userId()))
        .andExpect(jsonPath("$.data.email").value(OWNER_EMAIL))
        .andExpect(jsonPath("$.data.name").value("김민수"))
        .andExpect(jsonPath("$.data.notifyOptIn").value(false))
        .andExpect(jsonPath("$.data.isDemo").value(false))
        .andExpect(jsonPath("$.data.length()").value(5));

    Map<String, Object> after = userRow(owner.userId());
    assertThat(after.get("notify_opt_in")).isEqualTo(false);
    assertUnchangedExceptNotify(before, after);

    mockMvc
        .perform(get("/api/me").cookie(owner.session()))
        .andExpect(jsonPath("$.data.notifyOptIn").value(false));
  }

  @Test
  @DisplayName("이미 같은 값으로 PATCH해도 200으로 그 값을 돌려준다")
  void patchWithSameValueIsOk() throws Exception {
    Login owner = signup(OWNER_EMAIL, "김민수", true);

    mockMvc
        .perform(withCsrf(patch("/api/me"), owner).content("{\"notifyOptIn\":true}"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.data.notifyOptIn").value(true));
  }

  @Test
  @DisplayName("다른 필드를 함께 보내면 무시하고 notify_opt_in만 바꾼다")
  void patchIgnoresOtherFields() throws Exception {
    Login owner = signup(OWNER_EMAIL, "김민수", false);
    Map<String, Object> before = userRow(owner.userId());

    mockMvc
        .perform(
            withCsrf(patch("/api/me"), owner)
                .content(
                    "{\"notifyOptIn\":true,\"userId\":999,\"email\":\"hacked@example.com\","
                        + "\"name\":\"바뀐이름\",\"isDemo\":true,\"status\":\"WITHDRAWN\","
                        + "\"passwordHash\":\"x\",\"termsAgreedAt\":\"2020-01-01T00:00:00\"}"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.data.userId").value(owner.userId()))
        .andExpect(jsonPath("$.data.email").value(OWNER_EMAIL))
        .andExpect(jsonPath("$.data.name").value("김민수"))
        .andExpect(jsonPath("$.data.notifyOptIn").value(true))
        .andExpect(jsonPath("$.data.isDemo").value(false));

    Map<String, Object> after = userRow(owner.userId());
    assertThat(after.get("notify_opt_in")).isEqualTo(true);
    assertUnchangedExceptNotify(before, after);
  }

  @Test
  @DisplayName("notifyOptIn이 없거나 null이면 400 INVALID_INPUT과 fields를 돌려주고 바꾸지 않는다")
  void patchWithoutNotifyOptInIsInvalid() throws Exception {
    Login owner = signup(OWNER_EMAIL, "김민수", true);

    for (String body : new String[] {"{}", "{\"notifyOptIn\":null}", "{\"name\":\"x\"}"}) {
      mockMvc
          .perform(withCsrf(patch("/api/me"), owner).content(body))
          .andExpect(status().isBadRequest())
          .andExpect(jsonPath("$.code").value("INVALID_INPUT"))
          .andExpect(jsonPath("$.data.fields[0].field").value("notifyOptIn"))
          .andExpect(jsonPath("$.data.fields[0].message").value("알림 수신 동의 여부를 보내 주세요"));
    }
    assertThat(userRow(owner.userId()).get("notify_opt_in")).isEqualTo(true);
  }

  @Test
  @DisplayName("notifyOptIn 타입이 틀리거나 JSON이 깨졌거나 본문이 없으면 400 INVALID_INPUT")
  void patchWithUnreadableBodyIsInvalid() throws Exception {
    Login owner = signup(OWNER_EMAIL, "김민수", true);

    for (String body : new String[] {"{\"notifyOptIn\":\"abc\"}", "{\"notifyOptIn\":", ""}) {
      mockMvc
          .perform(withCsrf(patch("/api/me"), owner).content(body))
          .andExpect(status().isBadRequest())
          .andExpect(jsonPath("$.code").value("INVALID_INPUT"));
    }
    assertThat(userRow(owner.userId()).get("notify_opt_in")).isEqualTo(true);
  }

  @Test
  @DisplayName("로그인했어도 CSRF 토큰 없이 PATCH하면 403 FORBIDDEN이고 바꾸지 않는다")
  void patchWithoutCsrfIsForbidden() throws Exception {
    Login owner = signup(OWNER_EMAIL, "김민수", true);

    mockMvc
        .perform(
            patch("/api/me")
                .cookie(owner.session())
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"notifyOptIn\":false}"))
        .andExpect(status().isForbidden())
        .andExpect(jsonPath("$.code").value("FORBIDDEN"));
    assertThat(userRow(owner.userId()).get("notify_opt_in")).isEqualTo(true);
  }

  @Test
  @DisplayName("PATCH해도 다른 사용자의 행은 그대로다")
  void patchDoesNotTouchOtherUsers() throws Exception {
    Login owner = signup(OWNER_EMAIL, "김민수", true);
    Login other = signup(OTHER_EMAIL, "박지은", true);
    Map<String, Object> otherBefore = userRow(other.userId());

    mockMvc
        .perform(withCsrf(patch("/api/me"), owner).content("{\"notifyOptIn\":false}"))
        .andExpect(status().isOk());

    assertThat(userRow(other.userId())).isEqualTo(otherBefore);
    mockMvc
        .perform(get("/api/me").cookie(other.session()))
        .andExpect(jsonPath("$.data.userId").value(other.userId()))
        .andExpect(jsonPath("$.data.notifyOptIn").value(true));
  }

  @Test
  @DisplayName("세션은 있는데 users 행이 없으면 GET·PATCH 모두 401 UNAUTHORIZED")
  void missingUserRowIsUnauthorized() throws Exception {
    Login owner = signup(OWNER_EMAIL, "김민수", true);
    jdbcTemplate.update("DELETE FROM users WHERE id = ?", owner.userId());

    mockMvc
        .perform(get("/api/me").cookie(owner.session()))
        .andExpect(status().isUnauthorized())
        .andExpect(jsonPath("$.code").value("UNAUTHORIZED"));
    mockMvc
        .perform(withCsrf(patch("/api/me"), owner).content("{\"notifyOptIn\":false}"))
        .andExpect(status().isUnauthorized())
        .andExpect(jsonPath("$.code").value("UNAUTHORIZED"));
  }

  private record Login(Long userId, Cookie session, Cookie token) {}

  private Login signup(String email, String name, boolean notifyOptIn) throws Exception {
    Cookie token = xsrfToken();
    var response =
        mockMvc
            .perform(
                post("/api/auth/signup")
                    .cookie(token)
                    .header("X-XSRF-TOKEN", token.getValue())
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(
                        "{\"email\":\""
                            + email
                            + "\",\"password\":\"Password123!\","
                            + "\"passwordConfirm\":\"Password123!\",\"name\":\""
                            + name
                            + "\",\"termsAgreed\":true,\"notifyOptIn\":"
                            + notifyOptIn
                            + "}"))
            .andExpect(status().isCreated())
            .andReturn()
            .getResponse();
    Long userId =
        jdbcTemplate.queryForObject("SELECT id FROM users WHERE email = ?", Long.class, email);
    return new Login(userId, response.getCookie("SESSION"), response.getCookie("XSRF-TOKEN"));
  }

  private Cookie xsrfToken() throws Exception {
    Cookie token =
        mockMvc
            .perform(get("/api/time"))
            .andExpect(status().isOk())
            .andReturn()
            .getResponse()
            .getCookie("XSRF-TOKEN");
    assertThat(token).isNotNull();
    return token;
  }

  private static MockHttpServletRequestBuilder withCsrf(
      MockHttpServletRequestBuilder builder, Login login) {
    return builder
        .cookie(login.session(), login.token())
        .header("X-XSRF-TOKEN", login.token().getValue())
        .contentType(MediaType.APPLICATION_JSON);
  }

  private Map<String, Object> userRow(Long userId) {
    return jdbcTemplate.queryForMap(
        "SELECT id, email, password_hash, name, is_demo, terms_agreed_at, notify_opt_in, status,"
            + " created_at FROM users WHERE id = ?",
        userId);
  }

  private static void assertUnchangedExceptNotify(
      Map<String, Object> before, Map<String, Object> after) {
    for (String column :
        new String[] {
          "id",
          "email",
          "password_hash",
          "name",
          "is_demo",
          "terms_agreed_at",
          "status",
          "created_at"
        }) {
      assertThat(after.get(column)).as(column).isEqualTo(before.get(column));
    }
  }
}
