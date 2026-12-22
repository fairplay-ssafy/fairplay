package com.fairplay.notification;

import static org.mockito.BDDMockito.given;
import static org.mockito.BDDMockito.willThrow;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.authentication;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fairplay.global.config.ClockConfig;
import com.fairplay.global.config.SecurityConfig;
import com.fairplay.global.config.ServerTimeHeaderFilter;
import com.fairplay.global.error.BusinessException;
import com.fairplay.global.error.ErrorCode;
import com.fairplay.notification.domain.NotificationType;
import com.fairplay.notification.dto.NotificationListResponse;
import com.fairplay.notification.dto.NotificationResponse;
import com.fairplay.user.LoginUser;
import com.fairplay.user.SessionLogin;
import java.time.OffsetDateTime;
import java.util.List;
import org.hamcrest.Matchers;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

@WebMvcTest(NotificationController.class)
@Import({ClockConfig.class, ServerTimeHeaderFilter.class, SecurityConfig.class, SessionLogin.class})
class NotificationControllerTest {

  private static final Long USER_ID = 17L;
  private static final Long NOTIFICATION_ID = 301L;

  @Autowired MockMvc mockMvc;
  @MockitoBean NotificationService notificationService;

  @Test
  @DisplayName("목록을 조회하면 200과 안 읽은 수, 명세의 필드 7개를 담은 알림을 준다")
  void listReturnsItems() throws Exception {
    given(notificationService.getMyNotifications(USER_ID, null))
        .willReturn(
            new NotificationListResponse(
                1,
                List.of(
                    new NotificationResponse(
                        302L,
                        NotificationType.OFFERED,
                        "자리가 잡혀 있어요",
                        "테스트 시설 · 12/23 (수) 10:00 · 10분 안에 결제하세요",
                        9002L,
                        false,
                        OffsetDateTime.parse("2026-12-22T15:00:30+09:00")),
                    new NotificationResponse(
                        301L,
                        NotificationType.HANDED_OVER,
                        "다음 대기자에게 넘어갔어요",
                        "테스트 시설 · 12/23 (수) 10:00",
                        9001L,
                        true,
                        OffsetDateTime.parse("2026-12-22T14:00:00+09:00")))));

    mockMvc
        .perform(get("/api/me/notifications").with(login()))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.code").value("OK"))
        .andExpect(jsonPath("$.data.length()").value(2))
        .andExpect(jsonPath("$.data.unreadCount").value(1))
        .andExpect(jsonPath("$.data.items.length()").value(2))
        .andExpect(jsonPath("$.data.items[0].length()").value(7))
        .andExpect(jsonPath("$.data.items[0].notificationId").value(302))
        .andExpect(jsonPath("$.data.items[0].type").value("OFFERED"))
        .andExpect(jsonPath("$.data.items[0].title").value("자리가 잡혀 있어요"))
        .andExpect(
            jsonPath("$.data.items[0].body").value("테스트 시설 · 12/23 (수) 10:00 · 10분 안에 결제하세요"))
        .andExpect(jsonPath("$.data.items[0].reservationId").value(9002))
        .andExpect(jsonPath("$.data.items[0].read").value(false))
        .andExpect(jsonPath("$.data.items[0].createdAt").value("2026-12-22T15:00:30+09:00"))
        .andExpect(jsonPath("$.data.items[1].notificationId").value(301))
        .andExpect(jsonPath("$.data.items[1].read").value(true));
  }

  @Test
  @DisplayName("after가 숫자면 그 값으로 조회한다")
  void listPassesAfter() throws Exception {
    given(notificationService.getMyNotifications(USER_ID, 300L))
        .willReturn(new NotificationListResponse(0, List.of()));

    mockMvc
        .perform(get("/api/me/notifications").param("after", "300").with(login()))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.data.unreadCount").value(0))
        .andExpect(jsonPath("$.data.items").isEmpty());

    verify(notificationService).getMyNotifications(USER_ID, 300L);
  }

  @Test
  @DisplayName("after가 빈 값이면 after 없이 전체를 조회한다")
  void listTreatsBlankAfterAsAbsent() throws Exception {
    given(notificationService.getMyNotifications(USER_ID, null))
        .willReturn(new NotificationListResponse(0, List.of()));

    mockMvc
        .perform(get("/api/me/notifications").param("after", "").with(login()))
        .andExpect(status().isOk());

    verify(notificationService).getMyNotifications(USER_ID, null);
  }

  @ParameterizedTest
  @ValueSource(strings = {"abc", "1.5", "99999999999999999999"})
  @DisplayName("after가 숫자가 아니면 400 INVALID_INPUT과 after 필드를 주고 조회하지 않는다")
  void listRejectsInvalidAfter(String after) throws Exception {
    mockMvc
        .perform(get("/api/me/notifications").param("after", after).with(login()))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value("INVALID_INPUT"))
        .andExpect(jsonPath("$.message").value(ErrorCode.INVALID_INPUT.getMessage()))
        .andExpect(jsonPath("$.data.fields.length()").value(1))
        .andExpect(jsonPath("$.data.fields[0].field").value("after"));

    verifyNoInteractions(notificationService);
  }

  @Test
  @DisplayName("로그인하지 않고 목록을 조회하면 401 UNAUTHORIZED를 주고 조회하지 않는다")
  void listRejectsWithoutLogin() throws Exception {
    mockMvc
        .perform(get("/api/me/notifications"))
        .andExpect(status().isUnauthorized())
        .andExpect(jsonPath("$.code").value("UNAUTHORIZED"));

    verifyNoInteractions(notificationService);
  }

  @Test
  @DisplayName("읽음 처리하면 204이고 본문이 없다")
  void readReturnsNoContent() throws Exception {
    mockMvc
        .perform(readRequest().with(login()))
        .andExpect(status().isNoContent())
        .andExpect(content().string(""));

    verify(notificationService).read(USER_ID, NOTIFICATION_ID);
  }

  @ParameterizedTest
  @EnumSource(
      value = ErrorCode.class,
      names = {"NOT_FOUND", "FORBIDDEN"})
  @DisplayName("없거나 남의 알림이면 명세의 상태와 코드·문구를 준다")
  void readReturnsError(ErrorCode errorCode) throws Exception {
    willThrow(new BusinessException(errorCode))
        .given(notificationService)
        .read(USER_ID, NOTIFICATION_ID);

    mockMvc
        .perform(readRequest().with(login()))
        .andExpect(status().is(errorCode.getStatus().value()))
        .andExpect(jsonPath("$.code").value(errorCode.name()))
        .andExpect(jsonPath("$.message").value(errorCode.getMessage()));
  }

  @Test
  @DisplayName("알림 id가 숫자가 아니면 500이 아니라 400 INVALID_INPUT과 파라미터 이름을 주고 읽음 처리하지 않는다")
  void readRejectsNonNumericId() throws Exception {
    mockMvc
        .perform(
            patch("/api/notifications/{notificationId}/read", "abc").with(csrf()).with(login()))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value("INVALID_INPUT"))
        .andExpect(jsonPath("$.message").value(ErrorCode.INVALID_INPUT.getMessage()))
        .andExpect(jsonPath("$.data.fields.length()").value(1))
        .andExpect(jsonPath("$.data.fields[0].field").value("notificationId"))
        .andExpect(jsonPath("$.data.fields[0].message").value(Matchers.notNullValue()));

    verifyNoInteractions(notificationService);
  }

  @Test
  @DisplayName("로그인하지 않고 읽음 처리하면 401 UNAUTHORIZED를 주고 처리하지 않는다")
  void readRejectsWithoutLogin() throws Exception {
    mockMvc
        .perform(readRequest())
        .andExpect(status().isUnauthorized())
        .andExpect(jsonPath("$.code").value("UNAUTHORIZED"));

    verifyNoInteractions(notificationService);
  }

  @Test
  @DisplayName("로그인했어도 CSRF 토큰 없이 읽음 처리하면 403을 주고 처리하지 않는다")
  void readRejectsWithoutCsrf() throws Exception {
    mockMvc
        .perform(patch("/api/notifications/{notificationId}/read", NOTIFICATION_ID).with(login()))
        .andExpect(status().isForbidden())
        .andExpect(jsonPath("$.code").value("FORBIDDEN"));

    verifyNoInteractions(notificationService);
  }

  @Test
  @DisplayName("모두 읽음 처리하면 204이고 본문이 없다")
  void readAllReturnsNoContent() throws Exception {
    mockMvc
        .perform(readAllRequest().with(login()))
        .andExpect(status().isNoContent())
        .andExpect(content().string(""));

    verify(notificationService).readAll(USER_ID);
  }

  @Test
  @DisplayName("로그인하지 않고 모두 읽음 처리하면 401 UNAUTHORIZED를 주고 처리하지 않는다")
  void readAllRejectsWithoutLogin() throws Exception {
    mockMvc
        .perform(readAllRequest())
        .andExpect(status().isUnauthorized())
        .andExpect(jsonPath("$.code").value("UNAUTHORIZED"));

    verifyNoInteractions(notificationService);
  }

  @Test
  @DisplayName("로그인했어도 CSRF 토큰 없이 모두 읽음 처리하면 403을 주고 처리하지 않는다")
  void readAllRejectsWithoutCsrf() throws Exception {
    mockMvc
        .perform(patch("/api/me/notifications/read-all").with(login()))
        .andExpect(status().isForbidden())
        .andExpect(jsonPath("$.code").value("FORBIDDEN"));

    verifyNoInteractions(notificationService);
  }

  private static MockHttpServletRequestBuilder readRequest() {
    return patch("/api/notifications/{notificationId}/read", NOTIFICATION_ID).with(csrf());
  }

  private static MockHttpServletRequestBuilder readAllRequest() {
    return patch("/api/me/notifications/read-all").with(csrf());
  }

  private static RequestPostProcessor login() {
    return authentication(
        UsernamePasswordAuthenticationToken.authenticated(new LoginUser(USER_ID), null, List.of()));
  }
}
