package com.fairplay.waitlist;

import static org.mockito.BDDMockito.given;
import static org.mockito.BDDMockito.willThrow;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.authentication;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fairplay.global.config.ClockConfig;
import com.fairplay.global.config.SecurityConfig;
import com.fairplay.global.config.ServerTimeHeaderFilter;
import com.fairplay.global.error.BusinessException;
import com.fairplay.global.error.ErrorCode;
import com.fairplay.reservation.dto.ReservationSlotResponse;
import com.fairplay.user.LoginUser;
import com.fairplay.user.SessionLogin;
import com.fairplay.waitlist.domain.WaitlistStatus;
import com.fairplay.waitlist.dto.MyWaitlistListResponse;
import com.fairplay.waitlist.dto.MyWaitlistResponse;
import com.fairplay.waitlist.dto.WaitlistResponse;
import java.time.OffsetDateTime;
import java.util.List;
import org.hamcrest.Matchers;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

@WebMvcTest(WaitlistController.class)
@Import({ClockConfig.class, ServerTimeHeaderFilter.class, SecurityConfig.class, SessionLogin.class})
class WaitlistControllerTest {

  private static final Long USER_ID = 17L;
  private static final Long SLOT_ID = 507L;
  private static final Long WAITLIST_ID = 77L;

  @Autowired MockMvc mockMvc;
  @MockitoBean WaitlistService waitlistService;
  @MockitoBean MyWaitlistService myWaitlistService;

  @Test
  @DisplayName("등록하면 201과 명세의 필드 4개를 준다")
  void returnsCreated() throws Exception {
    given(waitlistService.register(USER_ID, SLOT_ID))
        .willReturn(new WaitlistResponse(77L, WaitlistStatus.WAITING, 4, 3));

    mockMvc
        .perform(registerRequest().with(login()))
        .andExpect(status().isCreated())
        .andExpect(jsonPath("$.code").value("OK"))
        .andExpect(jsonPath("$.data.length()").value(4))
        .andExpect(jsonPath("$.data.waitlistId").value(77))
        .andExpect(jsonPath("$.data.status").value("WAITING"))
        .andExpect(jsonPath("$.data.rank").value(4))
        .andExpect(jsonPath("$.data.ahead").value(3));
  }

  @ParameterizedTest
  @EnumSource(
      value = ErrorCode.class,
      names = {"SLOT_AVAILABLE", "WAITLIST_DUPLICATE", "WAITLIST_LIMIT_EXCEEDED"})
  @DisplayName("등록 제한에 걸리면 409와 그 코드·문구를 준다")
  void returnsConflict(ErrorCode errorCode) throws Exception {
    given(waitlistService.register(USER_ID, SLOT_ID)).willThrow(new BusinessException(errorCode));

    mockMvc
        .perform(registerRequest().with(login()))
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.code").value(errorCode.name()))
        .andExpect(jsonPath("$.message").value(errorCode.getMessage()));
  }

  @Test
  @DisplayName("로그인하지 않았으면 401 UNAUTHORIZED를 주고 등록을 시도하지 않는다")
  void rejectsWithoutLogin() throws Exception {
    mockMvc
        .perform(registerRequest())
        .andExpect(status().isUnauthorized())
        .andExpect(jsonPath("$.code").value("UNAUTHORIZED"));

    verifyNoInteractions(waitlistService);
  }

  @Test
  @DisplayName("대기를 취소하면 204이고 본문이 없다")
  void cancelReturnsNoContent() throws Exception {
    mockMvc
        .perform(cancelRequest().with(login()))
        .andExpect(status().isNoContent())
        .andExpect(content().string(""));

    verify(waitlistService).cancel(USER_ID, WAITLIST_ID);
  }

  @ParameterizedTest
  @EnumSource(
      value = ErrorCode.class,
      names = {"NOT_FOUND", "FORBIDDEN", "INVALID_STATE"})
  @DisplayName("취소할 수 없으면 명세의 상태와 코드·문구를 준다")
  void cancelReturnsError(ErrorCode errorCode) throws Exception {
    willThrow(new BusinessException(errorCode)).given(waitlistService).cancel(USER_ID, WAITLIST_ID);

    mockMvc
        .perform(cancelRequest().with(login()))
        .andExpect(status().is(errorCode.getStatus().value()))
        .andExpect(jsonPath("$.code").value(errorCode.name()))
        .andExpect(jsonPath("$.message").value(errorCode.getMessage()));
  }

  @Test
  @DisplayName("로그인하지 않고 취소하면 401 UNAUTHORIZED를 주고 취소를 시도하지 않는다")
  void cancelRejectsWithoutLogin() throws Exception {
    mockMvc
        .perform(cancelRequest())
        .andExpect(status().isUnauthorized())
        .andExpect(jsonPath("$.code").value("UNAUTHORIZED"));

    verifyNoInteractions(waitlistService);
  }

  @Test
  @DisplayName("내 대기 목록은 200과 명세의 필드를 주고, 해당 없는 필드도 null로 키를 남긴다")
  void listReturnsItems() throws Exception {
    ReservationSlotResponse slot =
        new ReservationSlotResponse(
            SLOT_ID,
            3L,
            "테스트 시설",
            "테니스장1",
            OffsetDateTime.parse("2026-12-23T10:00:00+09:00"),
            OffsetDateTime.parse("2026-12-23T12:00:00+09:00"),
            6000);
    given(myWaitlistService.getMyWaitlists(USER_ID))
        .willReturn(
            new MyWaitlistListResponse(
                2,
                3,
                List.of(
                    new MyWaitlistResponse(
                        78L,
                        WaitlistStatus.OFFERED,
                        9002L,
                        OffsetDateTime.parse("2026-12-22T15:10:00+09:00"),
                        null,
                        null,
                        slot),
                    new MyWaitlistResponse(77L, WaitlistStatus.WAITING, null, null, 2, 1, slot))));

    mockMvc
        .perform(get("/api/me/waitlists").with(login()))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.code").value("OK"))
        .andExpect(jsonPath("$.data.length()").value(3))
        .andExpect(jsonPath("$.data.activeCount").value(2))
        .andExpect(jsonPath("$.data.limit").value(3))
        .andExpect(jsonPath("$.data.items.length()").value(2))
        .andExpect(jsonPath("$.data.items[0].length()").value(7))
        .andExpect(jsonPath("$.data.items[0].waitlistId").value(78))
        .andExpect(jsonPath("$.data.items[0].status").value("OFFERED"))
        .andExpect(jsonPath("$.data.items[0].reservationId").value(9002))
        .andExpect(jsonPath("$.data.items[0].expiresAt").value("2026-12-22T15:10:00+09:00"))
        .andExpect(jsonPath("$.data.items[0].rank").value(Matchers.nullValue()))
        .andExpect(jsonPath("$.data.items[0].ahead").value(Matchers.nullValue()))
        .andExpect(jsonPath("$.data.items[0].slot.length()").value(7))
        .andExpect(jsonPath("$.data.items[0].slot.startAt").value("2026-12-23T10:00:00+09:00"))
        .andExpect(jsonPath("$.data.items[1].length()").value(7))
        .andExpect(jsonPath("$.data.items[1].waitlistId").value(77))
        .andExpect(jsonPath("$.data.items[1].status").value("WAITING"))
        .andExpect(jsonPath("$.data.items[1].reservationId").value(Matchers.nullValue()))
        .andExpect(jsonPath("$.data.items[1].expiresAt").value(Matchers.nullValue()))
        .andExpect(jsonPath("$.data.items[1].rank").value(2))
        .andExpect(jsonPath("$.data.items[1].ahead").value(1));
  }

  @Test
  @DisplayName("로그인하지 않고 목록을 조회하면 401 UNAUTHORIZED를 주고 조회하지 않는다")
  void listRejectsWithoutLogin() throws Exception {
    mockMvc
        .perform(get("/api/me/waitlists"))
        .andExpect(status().isUnauthorized())
        .andExpect(jsonPath("$.code").value("UNAUTHORIZED"));

    verifyNoInteractions(myWaitlistService);
  }

  @Test
  @DisplayName("대기 id가 숫자가 아니면 500이 아니라 400 INVALID_INPUT과 파라미터 이름을 주고 취소를 시도하지 않는다")
  void cancelRejectsNonNumericId() throws Exception {
    mockMvc
        .perform(delete("/api/waitlists/{waitlistId}", "abc").with(csrf()).with(login()))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value("INVALID_INPUT"))
        .andExpect(jsonPath("$.data.fields[0].field").value("waitlistId"));

    verifyNoInteractions(waitlistService);
  }

  private static MockHttpServletRequestBuilder cancelRequest() {
    return delete("/api/waitlists/{waitlistId}", WAITLIST_ID).with(csrf());
  }

  private static MockHttpServletRequestBuilder registerRequest() {
    return post("/api/slots/{slotId}/waitlist", SLOT_ID).with(csrf());
  }

  private static RequestPostProcessor login() {
    return authentication(
        UsernamePasswordAuthenticationToken.authenticated(new LoginUser(USER_ID), null, List.of()));
  }
}
