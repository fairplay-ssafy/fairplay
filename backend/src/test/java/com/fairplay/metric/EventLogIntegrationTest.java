package com.fairplay.metric;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fairplay.TestcontainersConfiguration;
import jakarta.servlet.http.Cookie;
import java.nio.charset.StandardCharsets;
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
 * 커밋된 event_log 행을 JDBC로 다시 읽어 확인하므로 테스트 메서드에 @Transactional을 붙이지 않는다.
 *
 * <p>CSRF 토큰과 로그인은 {@code csrf()}·{@code authentication()} 대신 실제 흐름(GET /api/time의 XSRF-TOKEN 쿠키,
 * 회원가입 세션)으로 만든다. {@code csrf()}는 공유 컨텍스트의 CsrfFilter 저장소를 세션 저장소로 바꿔 두어, 같은 컨텍스트를 쓰는
 * LoginIntegrationTest의 쿠키 발급을 깨뜨린다.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
class EventLogIntegrationTest {

  /** application.yml fairplay.event-log.props-max-bytes 기본값 */
  private static final int PROPS_MAX_BYTES = 2048;

  /** {"k":"..."}에서 값을 뺀 바이트 수 */
  private static final int WRAPPER_BYTES = "{\"k\":\"\"}".length();

  @Autowired MockMvc mockMvc;
  @Autowired JdbcTemplate jdbcTemplate;

  @BeforeEach
  void setUp() {
    cleanUp();
  }

  /** event_log가 users를 참조하므로, 컨텍스트를 함께 쓰는 다른 테스트가 users를 지울 수 있게 남기지 않는다. */
  @AfterEach
  void cleanUp() {
    jdbcTemplate.update("DELETE FROM event_log");
    jdbcTemplate.update("DELETE FROM users WHERE email LIKE 'event-log-%'");
  }

  @Test
  @DisplayName("로그인하지 않고 보내면 user_id NULL, RECORDED로 남기고 props를 JSON으로 저장한다")
  void savesAnonymousEvent() throws Exception {
    mockMvc
        .perform(
            request(
                "{\"sessionId\":\"ut-07\",\"name\":\"reserve_click\","
                    + "\"props\":{\"slotId\":507,\"utm\":{\"source\":\"instagram\"}}}"))
        .andExpect(status().isAccepted())
        .andExpect(jsonPath("$.code").value("OK"));

    Map<String, Object> row =
        jdbcTemplate.queryForMap(
            "SELECT user_id, session_id, name, status, created_at, "
                + "JSON_TYPE(props) AS props_type, "
                + "JSON_EXTRACT(props, '$.slotId') AS slot_id, "
                + "JSON_UNQUOTE(JSON_EXTRACT(props, '$.utm.source')) AS utm_source "
                + "FROM event_log");
    assertThat(row.get("user_id")).isNull();
    assertThat(row.get("session_id")).isEqualTo("ut-07");
    assertThat(row.get("name")).isEqualTo("reserve_click");
    assertThat(row.get("status")).isEqualTo("RECORDED");
    assertThat(row.get("created_at")).isNotNull();
    assertThat(row.get("props_type")).isEqualTo("OBJECT");
    assertThat(row.get("slot_id")).hasToString("507");
    assertThat(row.get("utm_source")).isEqualTo("instagram");
  }

  @Test
  @DisplayName("로그인하고 보내면 세션의 userId를 user_id로 남긴다")
  void savesLoggedInUserId() throws Exception {
    Cookie token = xsrfToken();
    var signup =
        mockMvc
            .perform(
                post("/api/auth/signup")
                    .cookie(token)
                    .header("X-XSRF-TOKEN", token.getValue())
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(
                        "{\"email\":\"event-log-owner@example.com\",\"password\":\"Password123!\","
                            + "\"passwordConfirm\":\"Password123!\",\"name\":\"김민수\","
                            + "\"termsAgreed\":true,\"notifyOptIn\":false}"))
            .andExpect(status().isCreated())
            .andReturn()
            .getResponse();
    Cookie session = signup.getCookie("SESSION");
    Cookie nextToken = signup.getCookie("XSRF-TOKEN");
    Long userId =
        jdbcTemplate.queryForObject(
            "SELECT id FROM users WHERE email = 'event-log-owner@example.com'", Long.class);

    mockMvc
        .perform(
            post("/api/events")
                .cookie(session, nextToken)
                .header("X-XSRF-TOKEN", nextToken.getValue())
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"sessionId\":\"ut-08\",\"name\":\"pay_click\",\"userId\":999}"))
        .andExpect(status().isAccepted());

    assertThat(jdbcTemplate.queryForObject("SELECT user_id FROM event_log", Long.class))
        .isEqualTo(userId);
  }

  @Test
  @DisplayName("props가 없으면 JSON null이 아니라 SQL NULL로 남긴다")
  void savesNullProps() throws Exception {
    mockMvc
        .perform(request("{\"sessionId\":\"lp-1\",\"name\":\"hero_cta_click\",\"props\":null}"))
        .andExpect(status().isAccepted());

    assertThat(
            jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM event_log WHERE props IS NULL", Integer.class))
        .isEqualTo(1);
  }

  @Test
  @DisplayName("props를 직렬화한 UTF-8 크기가 한도와 같으면 남긴다")
  void savesPropsAtLimit() throws Exception {
    // "가"는 UTF-8 3바이트라 글자 수가 아니라 바이트로 재는지 확인한다
    String value = "가".repeat((PROPS_MAX_BYTES - WRAPPER_BYTES) / 3);
    assertThat(WRAPPER_BYTES + value.getBytes(StandardCharsets.UTF_8).length)
        .isEqualTo(PROPS_MAX_BYTES);

    mockMvc.perform(request(bodyWithProp(value))).andExpect(status().isAccepted());

    assertThat(jdbcTemplate.queryForObject("SELECT COUNT(*) FROM event_log", Integer.class))
        .isEqualTo(1);
  }

  @Test
  @DisplayName("props를 직렬화한 UTF-8 크기가 한도를 넘으면 400 INVALID_INPUT, fields에 props를 주고 남기지 않는다")
  void rejectsPropsOverLimit() throws Exception {
    String value = "가".repeat((PROPS_MAX_BYTES - WRAPPER_BYTES) / 3) + "a";
    assertThat(WRAPPER_BYTES + value.getBytes(StandardCharsets.UTF_8).length)
        .isEqualTo(PROPS_MAX_BYTES + 1);

    mockMvc
        .perform(request(bodyWithProp(value)))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value("INVALID_INPUT"))
        .andExpect(jsonPath("$.data.fields.length()").value(1))
        .andExpect(jsonPath("$.data.fields[0].field").value("props"))
        .andExpect(jsonPath("$.data.fields[0].message").value("props는 2048바이트 이하여야 해요"));

    assertThat(jdbcTemplate.queryForObject("SELECT COUNT(*) FROM event_log", Integer.class))
        .isZero();
  }

  @Test
  @DisplayName("정해진 이름이 아니면 400이고 남기지 않는다")
  void rejectsUnknownName() throws Exception {
    mockMvc
        .perform(request("{\"sessionId\":\"s-1\",\"name\":\"unknown_click\"}"))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.data.fields[0].field").value("name"));

    assertThat(jdbcTemplate.queryForObject("SELECT COUNT(*) FROM event_log", Integer.class))
        .isZero();
  }

  private static String bodyWithProp(String value) {
    return "{\"sessionId\":\"s-1\",\"name\":\"search_submit\",\"props\":{\"k\":\"" + value + "\"}}";
  }

  private MockHttpServletRequestBuilder request(String body) throws Exception {
    Cookie token = xsrfToken();
    return post("/api/events")
        .cookie(token)
        .header("X-XSRF-TOKEN", token.getValue())
        .contentType(MediaType.APPLICATION_JSON)
        .characterEncoding("UTF-8")
        .content(body);
  }

  /** 프론트처럼 공개 GET /api/time으로 XSRF-TOKEN 쿠키를 받는다. */
  private Cookie xsrfToken() throws Exception {
    Cookie token =
        mockMvc.perform(get("/api/time")).andReturn().getResponse().getCookie("XSRF-TOKEN");
    assertThat(token).isNotNull();
    return token;
  }
}
