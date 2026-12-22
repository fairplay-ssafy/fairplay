package com.fairplay.metric;

import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.authentication;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fairplay.global.config.ClockConfig;
import com.fairplay.global.config.SecurityConfig;
import com.fairplay.global.config.ServerTimeHeaderFilter;
import com.fairplay.metric.dto.RecordEventRequest;
import com.fairplay.user.LoginUser;
import com.fairplay.user.SessionLogin;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

@WebMvcTest(EventLogController.class)
@Import({ClockConfig.class, ServerTimeHeaderFilter.class, SecurityConfig.class, SessionLogin.class})
class EventLogControllerTest {

  private static final Long USER_ID = 17L;

  @Autowired MockMvc mockMvc;
  @MockitoBean EventLogService eventLogService;

  /** docs/api-spec.md 9번 POST /api/events의 이름 11종. 코드의 상수가 아니라 문서를 옮겨 적어 서로 맞는지 확인한다. */
  static Stream<String> specNames() {
    return Stream.of(
        "reserve_click",
        "waitlist_click",
        "pay_click",
        "pay_retry_click",
        "notification_open",
        "home_card_click",
        "slot_list_refresh",
        "search_submit",
        "hero_cta_click",
        "signup_submit",
        "usability_optin");
  }

  @Test
  @DisplayName("로그인하지 않고 보내면 202와 빈 OK 응답을 주고 userId 없이 남긴다")
  void anonymousReturnsAccepted() throws Exception {
    mockMvc
        .perform(
            request(
                "{\"sessionId\":\"ut-07\",\"name\":\"reserve_click\",\"props\":{\"slotId\":507}}"))
        .andExpect(status().isAccepted())
        .andExpect(jsonPath("$.code").value("OK"))
        .andExpect(jsonPath("$.message").doesNotExist())
        .andExpect(jsonPath("$.data").doesNotExist());

    verify(eventLogService)
        .record(
            isNull(), eq(new RecordEventRequest("ut-07", "reserve_click", Map.of("slotId", 507))));
  }

  @Test
  @DisplayName("로그인하고 보내면 202를 주고 본문의 userId가 아니라 세션의 userId로 남긴다")
  void loggedInUsesSessionUserId() throws Exception {
    mockMvc
        .perform(
            request("{\"sessionId\":\"ut-07\",\"name\":\"pay_click\",\"userId\":999}")
                .with(login()))
        .andExpect(status().isAccepted())
        .andExpect(jsonPath("$.code").value("OK"));

    verify(eventLogService)
        .record(eq(USER_ID), eq(new RecordEventRequest("ut-07", "pay_click", null)));
  }

  @ParameterizedTest
  @MethodSource("specNames")
  @DisplayName("명세의 이름 11종은 모두 202다")
  void acceptsSpecNames(String name) throws Exception {
    mockMvc
        .perform(request("{\"sessionId\":\"s-1\",\"name\":\"" + name + "\"}"))
        .andExpect(status().isAccepted());
  }

  @ParameterizedTest
  @ValueSource(strings = {"unknown_click", "RESERVE_CLICK", " reserve_click", "reserve-click"})
  @DisplayName("정해진 이름이 아니면 400 INVALID_INPUT, fields에 name을 주고 남기지 않는다")
  void rejectsUnknownName(String name) throws Exception {
    mockMvc
        .perform(request("{\"sessionId\":\"s-1\",\"name\":\"" + name + "\"}"))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value("INVALID_INPUT"))
        .andExpect(jsonPath("$.data.fields.length()").value(1))
        .andExpect(jsonPath("$.data.fields[0].field").value("name"))
        .andExpect(jsonPath("$.data.fields[0].message").value("정해진 이벤트 이름이 아니에요"));

    verifyNoInteractions(eventLogService);
  }

  @ParameterizedTest
  @ValueSource(strings = {"{\"sessionId\":\"s-1\"}", "{\"sessionId\":\"s-1\",\"name\":\"  \"}"})
  @DisplayName("name이 없거나 비어 있으면 400 INVALID_INPUT, fields에 name 1건을 준다")
  void rejectsMissingName(String body) throws Exception {
    mockMvc
        .perform(request(body))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value("INVALID_INPUT"))
        .andExpect(jsonPath("$.data.fields.length()").value(1))
        .andExpect(jsonPath("$.data.fields[0].field").value("name"))
        .andExpect(jsonPath("$.data.fields[0].message").value("이벤트 이름을 입력해 주세요"));

    verifyNoInteractions(eventLogService);
  }

  @ParameterizedTest
  @ValueSource(
      strings = {"{\"name\":\"pay_click\"}", "{\"sessionId\":\"\",\"name\":\"pay_click\"}"})
  @DisplayName("sessionId가 없거나 비어 있으면 400 INVALID_INPUT, fields에 sessionId를 준다")
  void rejectsMissingSessionId(String body) throws Exception {
    mockMvc
        .perform(request(body))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value("INVALID_INPUT"))
        .andExpect(jsonPath("$.data.fields.length()").value(1))
        .andExpect(jsonPath("$.data.fields[0].field").value("sessionId"))
        .andExpect(jsonPath("$.data.fields[0].message").value("세션 ID를 입력해 주세요"));

    verifyNoInteractions(eventLogService);
  }

  @Test
  @DisplayName("sessionId가 64자면 202, 65자면 400 INVALID_INPUT이다")
  void limitsSessionIdLength() throws Exception {
    mockMvc
        .perform(request("{\"sessionId\":\"" + "a".repeat(64) + "\",\"name\":\"pay_click\"}"))
        .andExpect(status().isAccepted());

    mockMvc
        .perform(request("{\"sessionId\":\"" + "a".repeat(65) + "\",\"name\":\"pay_click\"}"))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value("INVALID_INPUT"))
        .andExpect(jsonPath("$.data.fields[0].field").value("sessionId"))
        .andExpect(jsonPath("$.data.fields[0].message").value("세션 ID는 64자 이하여야 해요"));
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "{\"sessionId\":\"s-1\",\"name\":\"pay_click\",\"props\":null}",
        "{\"sessionId\":\"s-1\",\"name\":\"pay_click\"}"
      })
  @DisplayName("props가 null이거나 없으면 202이고 props 없이 남긴다")
  void acceptsNullProps(String body) throws Exception {
    mockMvc.perform(request(body)).andExpect(status().isAccepted());

    verify(eventLogService).record(isNull(), eq(new RecordEventRequest("s-1", "pay_click", null)));
  }

  @Test
  @DisplayName("props가 빈 객체나 중첩 객체여도 202다")
  void acceptsObjectProps() throws Exception {
    mockMvc
        .perform(
            request(
                "{\"sessionId\":\"s-1\",\"name\":\"search_submit\","
                    + "\"props\":{\"utm\":{\"source\":\"instagram\"},\"tags\":[1,2]}}"))
        .andExpect(status().isAccepted());

    verify(eventLogService)
        .record(
            isNull(),
            eq(
                new RecordEventRequest(
                    "s-1",
                    "search_submit",
                    Map.of("utm", Map.of("source", "instagram"), "tags", List.of(1, 2)))));
  }

  /**
   * 지금은 GlobalExceptionHandler.handleUnreadable이 fields 없이(data null) 400을 준다. fields를 채우는 것은 #133에서
   * 다룬다.
   */
  @ParameterizedTest
  @ValueSource(strings = {"[1,2]", "\"abc\"", "123", "true"})
  @DisplayName("props가 객체가 아니면 400 INVALID_INPUT이고 남기지 않는다")
  void rejectsNonObjectProps(String props) throws Exception {
    mockMvc
        .perform(request("{\"sessionId\":\"s-1\",\"name\":\"pay_click\",\"props\":" + props + "}"))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value("INVALID_INPUT"))
        .andExpect(jsonPath("$.data").doesNotExist());

    verifyNoInteractions(eventLogService);
  }

  @Test
  @DisplayName("본문이 JSON이 아니면 400 INVALID_INPUT이고 남기지 않는다")
  void rejectsBrokenJson() throws Exception {
    mockMvc
        .perform(request("{\"sessionId\":"))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value("INVALID_INPUT"));

    verifyNoInteractions(eventLogService);
  }

  @Test
  @DisplayName("로그인하지 않고 CSRF 토큰 없이 보내면 401 UNAUTHORIZED이고 남기지 않는다")
  void anonymousWithoutCsrfIsUnauthorized() throws Exception {
    mockMvc
        .perform(requestWithoutCsrf())
        .andExpect(status().isUnauthorized())
        .andExpect(jsonPath("$.code").value("UNAUTHORIZED"));

    verifyNoInteractions(eventLogService);
  }

  @Test
  @DisplayName("로그인했어도 CSRF 토큰 없이 보내면 403 FORBIDDEN이고 남기지 않는다")
  void loggedInWithoutCsrfIsForbidden() throws Exception {
    mockMvc
        .perform(requestWithoutCsrf().with(login()))
        .andExpect(status().isForbidden())
        .andExpect(jsonPath("$.code").value("FORBIDDEN"));

    verifyNoInteractions(eventLogService);
  }

  private static MockHttpServletRequestBuilder request(String body) {
    return requestWithoutCsrf(body).with(csrf());
  }

  private static MockHttpServletRequestBuilder requestWithoutCsrf() {
    return requestWithoutCsrf("{\"sessionId\":\"s-1\",\"name\":\"pay_click\"}");
  }

  private static MockHttpServletRequestBuilder requestWithoutCsrf(String body) {
    return post("/api/events").contentType(MediaType.APPLICATION_JSON).content(body);
  }

  private static RequestPostProcessor login() {
    return authentication(
        UsernamePasswordAuthenticationToken.authenticated(new LoginUser(USER_ID), null, List.of()));
  }
}
