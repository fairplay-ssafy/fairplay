package com.fairplay.reservation;

import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.authentication;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fairplay.global.config.ClockConfig;
import com.fairplay.global.config.SecurityConfig;
import com.fairplay.global.config.ServerTimeHeaderFilter;
import com.fairplay.global.error.ErrorCode;
import com.fairplay.payment.domain.PaymentStatus;
import com.fairplay.reservation.domain.CloseReason;
import com.fairplay.reservation.domain.ReservationStatus;
import com.fairplay.reservation.domain.ReservationType;
import com.fairplay.reservation.dto.MyReservationListResponse;
import com.fairplay.reservation.dto.MyReservationListResponse.Counts;
import com.fairplay.reservation.dto.MyReservationResponse;
import com.fairplay.reservation.dto.ReservationSlotResponse;
import com.fairplay.reservation.dto.ReservationTab;
import com.fairplay.user.LoginUser;
import com.fairplay.user.SessionLogin;
import java.time.OffsetDateTime;
import java.util.List;
import org.hamcrest.Matchers;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

@WebMvcTest(MyReservationController.class)
@Import({ClockConfig.class, ServerTimeHeaderFilter.class, SecurityConfig.class, SessionLogin.class})
class MyReservationControllerTest {

  private static final String PATH = "/api/me/reservations";
  private static final Long USER_ID = 17L;
  private static final ReservationSlotResponse SLOT =
      new ReservationSlotResponse(
          508L,
          12L,
          "응봉공원 테니스장",
          "테니스장1",
          OffsetDateTime.parse("2026-12-05T20:00:00+09:00"),
          OffsetDateTime.parse("2026-12-05T22:00:00+09:00"),
          6000);

  @Autowired MockMvc mockMvc;
  @MockitoBean MyReservationService myReservationService;

  @Test
  @DisplayName("tab=upcoming이면 200과 두 탭의 건수, 명세의 필드를 모두 담은 항목을 준다")
  void returnsUpcoming() throws Exception {
    MyReservationResponse held =
        new MyReservationResponse(
            9002L,
            "FP-1205-0013",
            ReservationType.SUCCESSION,
            ReservationStatus.HELD,
            OffsetDateTime.parse("2026-12-05T18:26:30+09:00"),
            SLOT,
            PaymentStatus.PENDING,
            null,
            false,
            null);
    given(myReservationService.getMyReservations(USER_ID, ReservationTab.UPCOMING))
        .willReturn(new MyReservationListResponse(new Counts(3, 4), List.of(held)));

    mockMvc
        .perform(get(PATH).param("tab", "upcoming").with(login()))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.code").value("OK"))
        .andExpect(jsonPath("$.data.length()").value(2))
        .andExpect(jsonPath("$.data.counts.length()").value(2))
        .andExpect(jsonPath("$.data.counts.upcoming").value(3))
        .andExpect(jsonPath("$.data.counts.past").value(4))
        .andExpect(jsonPath("$.data.items.length()").value(1))
        .andExpect(jsonPath("$.data.items[0].length()").value(10))
        .andExpect(jsonPath("$.data.items[0].reservationId").value(9002))
        .andExpect(jsonPath("$.data.items[0].reservationNo").value("FP-1205-0013"))
        .andExpect(jsonPath("$.data.items[0].type").value("SUCCESSION"))
        .andExpect(jsonPath("$.data.items[0].status").value("HELD"))
        .andExpect(jsonPath("$.data.items[0].expiresAt").value("2026-12-05T18:26:30+09:00"))
        .andExpect(jsonPath("$.data.items[0].latestPaymentStatus").value("PENDING"))
        .andExpect(jsonPath("$.data.items[0].closeReason").value(Matchers.nullValue()))
        .andExpect(jsonPath("$.data.items[0].refunded").value(false))
        .andExpect(jsonPath("$.data.items[0].refundAmount").value(Matchers.nullValue()))
        .andExpect(jsonPath("$.data.items[0].slot.length()").value(7))
        .andExpect(jsonPath("$.data.items[0].slot.slotId").value(508))
        .andExpect(jsonPath("$.data.items[0].slot.facilityId").value(12))
        .andExpect(jsonPath("$.data.items[0].slot.facilityName").value("응봉공원 테니스장"))
        .andExpect(jsonPath("$.data.items[0].slot.spaceName").value("테니스장1"))
        .andExpect(jsonPath("$.data.items[0].slot.startAt").value("2026-12-05T20:00:00+09:00"))
        .andExpect(jsonPath("$.data.items[0].slot.endAt").value("2026-12-05T22:00:00+09:00"))
        .andExpect(jsonPath("$.data.items[0].slot.price").value(6000));
  }

  @Test
  @DisplayName("tab=past면 200과 종료 사유, 환불 여부와 금액을 준다")
  void returnsPast() throws Exception {
    MyReservationResponse cancelled =
        new MyReservationResponse(
            9001L,
            "FP-1205-0012",
            ReservationType.NORMAL,
            ReservationStatus.CANCELLED,
            OffsetDateTime.parse("2026-12-05T15:20:00+09:00"),
            SLOT,
            PaymentStatus.REFUNDED,
            CloseReason.USER_CANCEL,
            true,
            6000);
    given(myReservationService.getMyReservations(USER_ID, ReservationTab.PAST))
        .willReturn(new MyReservationListResponse(new Counts(0, 1), List.of(cancelled)));

    mockMvc
        .perform(get(PATH).param("tab", "past").with(login()))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.data.items[0].status").value("CANCELLED"))
        .andExpect(jsonPath("$.data.items[0].latestPaymentStatus").value("REFUNDED"))
        .andExpect(jsonPath("$.data.items[0].closeReason").value("USER_CANCEL"))
        .andExpect(jsonPath("$.data.items[0].refunded").value(true))
        .andExpect(jsonPath("$.data.items[0].refundAmount").value(6000));
  }

  @Test
  @DisplayName("세션이 없으면 401 UNAUTHORIZED를 주고 조회하지 않는다")
  void rejectsWithoutSession() throws Exception {
    mockMvc
        .perform(get(PATH).param("tab", "upcoming"))
        .andExpect(status().isUnauthorized())
        .andExpect(jsonPath("$.code").value("UNAUTHORIZED"));

    verifyNoInteractions(myReservationService);
  }

  @Test
  @DisplayName("tab이 없으면 400 INVALID_INPUT과 tab 필드 오류를 준다")
  void rejectsMissingTab() throws Exception {
    expectInvalidTab(mockMvc.perform(get(PATH).with(login())));
  }

  @ParameterizedTest
  @ValueSource(strings = {"", "UPCOMING", "all"})
  @DisplayName("tab이 upcoming, past가 아니면 400 INVALID_INPUT과 tab 필드 오류를 준다")
  void rejectsUnknownTab(String tab) throws Exception {
    expectInvalidTab(mockMvc.perform(get(PATH).param("tab", tab).with(login())));
  }

  private void expectInvalidTab(ResultActions result) throws Exception {
    result
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value("INVALID_INPUT"))
        .andExpect(jsonPath("$.message").value(ErrorCode.INVALID_INPUT.getMessage()))
        .andExpect(jsonPath("$.data.fields.length()").value(1))
        .andExpect(jsonPath("$.data.fields[0].field").value("tab"))
        .andExpect(
            jsonPath("$.data.fields[0].message").value(ErrorCode.INVALID_INPUT.getMessage()));
    verifyNoInteractions(myReservationService);
  }

  private static RequestPostProcessor login() {
    return authentication(
        UsernamePasswordAuthenticationToken.authenticated(new LoginUser(USER_ID), null, List.of()));
  }
}
