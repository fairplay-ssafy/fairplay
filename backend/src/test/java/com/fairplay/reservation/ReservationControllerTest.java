package com.fairplay.reservation;

import static org.mockito.BDDMockito.given;
import static org.mockito.BDDMockito.willThrow;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fairplay.global.config.ClockConfig;
import com.fairplay.global.config.ServerTimeHeaderFilter;
import com.fairplay.global.error.BusinessException;
import com.fairplay.global.error.ErrorCode;
import com.fairplay.reservation.domain.CloseReason;
import com.fairplay.reservation.domain.ReservationStatus;
import com.fairplay.reservation.domain.ReservationType;
import com.fairplay.reservation.dto.AbandonReservationResponse;
import com.fairplay.reservation.dto.CancelReservationResponse;
import com.fairplay.reservation.dto.HandOver;
import com.fairplay.reservation.dto.HoldResult;
import com.fairplay.reservation.dto.ReservationResponse;
import com.fairplay.reservation.dto.SlotFullData;
import java.time.OffsetDateTime;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

@WebMvcTest(ReservationController.class)
@Import({
  ClockConfig.class,
  ServerTimeHeaderFilter.class,
  com.fairplay.global.config.SecurityConfig.class,
  com.fairplay.user.SessionLogin.class
})
class ReservationControllerTest {

  private static final Long USER_ID = 17L;
  private static final Long SLOT_ID = 507L;
  private static final Long RESERVATION_ID = 9001L;
  private static final ReservationResponse RESERVATION =
      new ReservationResponse(
          9001L,
          "FP-1205-0012",
          ReservationType.NORMAL,
          ReservationStatus.HELD,
          OffsetDateTime.parse("2026-12-05T15:20:00+09:00"),
          6000);

  @Autowired MockMvc mockMvc;
  @MockitoBean ReservationService reservationService;

  @Test
  @DisplayName("새로 잡으면 201과 명세의 필드를 모두 담은 예약을 준다")
  void returnsCreatedForNewHold() throws Exception {
    given(reservationService.hold(USER_ID, SLOT_ID)).willReturn(new HoldResult(true, RESERVATION));

    mockMvc
        .perform(
            holdRequest("{\"slotId\": 507}")
                .with(
                    org.springframework.security.test.web.servlet.request
                        .SecurityMockMvcRequestPostProcessors.authentication(
                        org.springframework.security.authentication
                            .UsernamePasswordAuthenticationToken.authenticated(
                            new com.fairplay.user.LoginUser(USER_ID), null, java.util.List.of()))))
        .andExpect(status().isCreated())
        .andExpect(jsonPath("$.code").value("OK"))
        .andExpect(jsonPath("$.data.length()").value(6))
        .andExpect(jsonPath("$.data.reservationId").value(9001))
        .andExpect(jsonPath("$.data.reservationNo").value("FP-1205-0012"))
        .andExpect(jsonPath("$.data.type").value("NORMAL"))
        .andExpect(jsonPath("$.data.status").value("HELD"))
        .andExpect(jsonPath("$.data.expiresAt").value("2026-12-05T15:20:00+09:00"))
        .andExpect(jsonPath("$.data.amount").value(6000));
  }

  @Test
  @DisplayName("무료 즉시 확정이면 201, status CONFIRMED, amount 0이고 expiresAt은 빠지지 않고 null로 온다")
  void returnsNullExpiresAtForFreeReservation() throws Exception {
    ReservationResponse free =
        new ReservationResponse(
            9001L, "FP-1205-0012", ReservationType.NORMAL, ReservationStatus.CONFIRMED, null, 0);
    given(reservationService.hold(USER_ID, SLOT_ID)).willReturn(new HoldResult(true, free));

    mockMvc
        .perform(
            holdRequest("{\"slotId\": 507}")
                .with(
                    org.springframework.security.test.web.servlet.request
                        .SecurityMockMvcRequestPostProcessors.authentication(
                        org.springframework.security.authentication
                            .UsernamePasswordAuthenticationToken.authenticated(
                            new com.fairplay.user.LoginUser(USER_ID), null, java.util.List.of()))))
        .andExpect(status().isCreated())
        .andExpect(jsonPath("$.data.length()").value(6))
        .andExpect(jsonPath("$.data.status").value("CONFIRMED"))
        .andExpect(jsonPath("$.data.expiresAt").value(org.hamcrest.Matchers.nullValue()))
        .andExpect(
            org.springframework.test.web.servlet.result.MockMvcResultMatchers.content()
                .string(org.hamcrest.Matchers.containsString("\"expiresAt\":null")))
        .andExpect(jsonPath("$.data.amount").value(0));
  }

  @Test
  @DisplayName("이미 잡은 예약이면 200과 그 예약을 준다")
  void returnsOkForExistingHold() throws Exception {
    given(reservationService.hold(USER_ID, SLOT_ID)).willReturn(new HoldResult(false, RESERVATION));

    mockMvc
        .perform(
            holdRequest("{\"slotId\": 507}")
                .with(
                    org.springframework.security.test.web.servlet.request
                        .SecurityMockMvcRequestPostProcessors.authentication(
                        org.springframework.security.authentication
                            .UsernamePasswordAuthenticationToken.authenticated(
                            new com.fairplay.user.LoginUser(USER_ID), null, java.util.List.of()))))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.code").value("OK"))
        .andExpect(jsonPath("$.data.reservationId").value(9001));
  }

  @Test
  @DisplayName("마감이면 409 SLOT_FULL과 현재 대기 인원을 준다")
  void returnsWaitingCountWhenFull() throws Exception {
    given(reservationService.hold(USER_ID, SLOT_ID))
        .willThrow(new BusinessException(ErrorCode.SLOT_FULL, new SlotFullData(3)));

    mockMvc
        .perform(
            holdRequest("{\"slotId\": 507}")
                .with(
                    org.springframework.security.test.web.servlet.request
                        .SecurityMockMvcRequestPostProcessors.authentication(
                        org.springframework.security.authentication
                            .UsernamePasswordAuthenticationToken.authenticated(
                            new com.fairplay.user.LoginUser(USER_ID), null, java.util.List.of()))))
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.code").value("SLOT_FULL"))
        .andExpect(jsonPath("$.message").value(ErrorCode.SLOT_FULL.getMessage()))
        .andExpect(jsonPath("$.data.waitingCount").value(3));
  }

  @Test
  @DisplayName("세션이 없으면 401 UNAUTHORIZED를 주고 예약을 시도하지 않는다")
  void rejectsWithoutSession() throws Exception {
    mockMvc
        .perform(holdRequest("{\"slotId\": 507}"))
        .andExpect(status().isUnauthorized())
        .andExpect(jsonPath("$.code").value("UNAUTHORIZED"));

    verifyNoInteractions(reservationService);
  }

  @Test
  @DisplayName("slotId가 없으면 400 INVALID_INPUT과 필드 오류를 준다")
  void rejectsMissingSlotId() throws Exception {
    mockMvc
        .perform(
            holdRequest("{}")
                .with(
                    org.springframework.security.test.web.servlet.request
                        .SecurityMockMvcRequestPostProcessors.authentication(
                        org.springframework.security.authentication
                            .UsernamePasswordAuthenticationToken.authenticated(
                            new com.fairplay.user.LoginUser(USER_ID), null, java.util.List.of()))))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value("INVALID_INPUT"))
        .andExpect(jsonPath("$.data.fields[0].field").value("slotId"));

    verifyNoInteractions(reservationService);
  }

  private static MockHttpServletRequestBuilder holdRequest(String body) {
    return post("/api/reservations")
        .with(
            org.springframework.security.test.web.servlet.request
                .SecurityMockMvcRequestPostProcessors.csrf())
        .contentType(MediaType.APPLICATION_JSON)
        .content(body);
  }

  @Test
  @DisplayName("확정 예약을 취소하면 200과 명세의 필드 4개를 준다")
  void cancelReturnsOk() throws Exception {
    given(reservationService.cancel(USER_ID, RESERVATION_ID))
        .willReturn(
            new CancelReservationResponse(
                RESERVATION_ID, ReservationStatus.CANCELLED, HandOver.WAITLIST, 6000));

    mockMvc
        .perform(cancelRequest().with(login()))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.code").value("OK"))
        .andExpect(jsonPath("$.data.length()").value(4))
        .andExpect(jsonPath("$.data.reservationId").value(9001))
        .andExpect(jsonPath("$.data.status").value("CANCELLED"))
        .andExpect(jsonPath("$.data.handOver").value("WAITLIST"))
        .andExpect(jsonPath("$.data.refundAmount").value(6000));
  }

  @ParameterizedTest
  @EnumSource(
      value = ErrorCode.class,
      names = {"NOT_FOUND", "FORBIDDEN", "INVALID_STATE", "CANCEL_DEADLINE_PASSED"})
  @DisplayName("취소할 수 없으면 명세의 상태와 코드·문구를 준다")
  void cancelReturnsError(ErrorCode errorCode) throws Exception {
    willThrow(new BusinessException(errorCode))
        .given(reservationService)
        .cancel(USER_ID, RESERVATION_ID);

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

    verifyNoInteractions(reservationService);
  }

  @Test
  @DisplayName("로그인했어도 CSRF 토큰 없이 취소하면 403을 주고 취소를 시도하지 않는다")
  void cancelRejectsWithoutCsrf() throws Exception {
    mockMvc
        .perform(post("/api/reservations/{reservationId}/cancel", RESERVATION_ID).with(login()))
        .andExpect(status().isForbidden())
        .andExpect(jsonPath("$.code").value("FORBIDDEN"));

    verifyNoInteractions(reservationService);
  }

  @Test
  @DisplayName("예약 id가 숫자가 아니면 500이 아니라 400 INVALID_INPUT과 파라미터 이름을 주고 취소를 시도하지 않는다")
  void cancelRejectsNonNumericId() throws Exception {
    mockMvc
        .perform(
            post("/api/reservations/{reservationId}/cancel", "abc")
                .with(
                    org.springframework.security.test.web.servlet.request
                        .SecurityMockMvcRequestPostProcessors.csrf())
                .with(login()))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value("INVALID_INPUT"))
        .andExpect(jsonPath("$.message").value(ErrorCode.INVALID_INPUT.getMessage()))
        .andExpect(jsonPath("$.data.fields.length()").value(1))
        .andExpect(jsonPath("$.data.fields[0].field").value("reservationId"));

    verifyNoInteractions(reservationService);
  }

  @Test
  @DisplayName("임시 예약을 포기하면 200과 명세의 필드 3개(EXPIRED·ABANDONED)를 준다")
  void abandonReturnsOk() throws Exception {
    given(reservationService.abandon(USER_ID, RESERVATION_ID))
        .willReturn(
            new AbandonReservationResponse(
                RESERVATION_ID, ReservationStatus.EXPIRED, CloseReason.ABANDONED));

    mockMvc
        .perform(abandonRequest().with(login()))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.code").value("OK"))
        .andExpect(jsonPath("$.data.length()").value(3))
        .andExpect(jsonPath("$.data.reservationId").value(9001))
        .andExpect(jsonPath("$.data.status").value("EXPIRED"))
        .andExpect(jsonPath("$.data.closeReason").value("ABANDONED"));
  }

  @ParameterizedTest
  @EnumSource(
      value = ErrorCode.class,
      names = {"NOT_FOUND", "FORBIDDEN", "INVALID_STATE", "PAYMENT_IN_PROGRESS"})
  @DisplayName("포기할 수 없으면 명세의 상태와 코드·문구를 주고 data는 없다")
  void abandonReturnsError(ErrorCode errorCode) throws Exception {
    willThrow(new BusinessException(errorCode))
        .given(reservationService)
        .abandon(USER_ID, RESERVATION_ID);

    mockMvc
        .perform(abandonRequest().with(login()))
        .andExpect(status().is(errorCode.getStatus().value()))
        .andExpect(jsonPath("$.code").value(errorCode.name()))
        .andExpect(jsonPath("$.message").value(errorCode.getMessage()))
        .andExpect(jsonPath("$.data").doesNotExist());
  }

  @Test
  @DisplayName("로그인하지 않고 포기하면 401 UNAUTHORIZED를 주고 포기를 시도하지 않는다")
  void abandonRejectsWithoutLogin() throws Exception {
    mockMvc
        .perform(abandonRequest())
        .andExpect(status().isUnauthorized())
        .andExpect(jsonPath("$.code").value("UNAUTHORIZED"));

    verifyNoInteractions(reservationService);
  }

  @Test
  @DisplayName("로그인했어도 CSRF 토큰 없이 포기하면 403을 주고 포기를 시도하지 않는다")
  void abandonRejectsWithoutCsrf() throws Exception {
    mockMvc
        .perform(post("/api/reservations/{reservationId}/abandon", RESERVATION_ID).with(login()))
        .andExpect(status().isForbidden())
        .andExpect(jsonPath("$.code").value("FORBIDDEN"));

    verifyNoInteractions(reservationService);
  }

  private static MockHttpServletRequestBuilder abandonRequest() {
    return post("/api/reservations/{reservationId}/abandon", RESERVATION_ID)
        .with(
            org.springframework.security.test.web.servlet.request
                .SecurityMockMvcRequestPostProcessors.csrf());
  }

  private static MockHttpServletRequestBuilder cancelRequest() {
    return post("/api/reservations/{reservationId}/cancel", RESERVATION_ID)
        .with(
            org.springframework.security.test.web.servlet.request
                .SecurityMockMvcRequestPostProcessors.csrf());
  }

  private static RequestPostProcessor login() {
    return org.springframework.security.test.web.servlet.request
        .SecurityMockMvcRequestPostProcessors.authentication(
        org.springframework.security.authentication.UsernamePasswordAuthenticationToken
            .authenticated(new com.fairplay.user.LoginUser(USER_ID), null, java.util.List.of()));
  }

  // --- 무료 승계 수락 (#178) ---

  @Test
  @DisplayName("무료 승계 예약을 수락하면 200과 생성 API와 같은 예약 필드 6개(CONFIRMED·amount 0)를 준다")
  void confirmReturnsOk() throws Exception {
    given(reservationService.confirmFreeSuccession(USER_ID, RESERVATION_ID))
        .willReturn(
            new ReservationResponse(
                RESERVATION_ID,
                "FP-1205-0013",
                ReservationType.SUCCESSION,
                ReservationStatus.CONFIRMED,
                OffsetDateTime.parse("2026-12-05T18:26:30+09:00"),
                0));

    mockMvc
        .perform(confirmRequest().with(login()))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.code").value("OK"))
        .andExpect(jsonPath("$.data.length()").value(6))
        .andExpect(jsonPath("$.data.reservationId").value(9001))
        .andExpect(jsonPath("$.data.reservationNo").value("FP-1205-0013"))
        .andExpect(jsonPath("$.data.type").value("SUCCESSION"))
        .andExpect(jsonPath("$.data.status").value("CONFIRMED"))
        .andExpect(jsonPath("$.data.expiresAt").value("2026-12-05T18:26:30+09:00"))
        .andExpect(jsonPath("$.data.amount").value(0));
  }

  @ParameterizedTest
  @EnumSource(
      value = ErrorCode.class,
      names = {"NOT_FOUND", "FORBIDDEN", "INVALID_STATE"})
  @DisplayName("수락할 수 없으면 명세의 상태와 코드·문구를 주고 data는 없다")
  void confirmReturnsError(ErrorCode errorCode) throws Exception {
    willThrow(new BusinessException(errorCode))
        .given(reservationService)
        .confirmFreeSuccession(USER_ID, RESERVATION_ID);

    mockMvc
        .perform(confirmRequest().with(login()))
        .andExpect(status().is(errorCode.getStatus().value()))
        .andExpect(jsonPath("$.code").value(errorCode.name()))
        .andExpect(jsonPath("$.message").value(errorCode.getMessage()))
        .andExpect(jsonPath("$.data").doesNotExist());
  }

  @Test
  @DisplayName("로그인하지 않고 수락하면 401 UNAUTHORIZED를 주고 수락을 시도하지 않는다")
  void confirmRejectsWithoutLogin() throws Exception {
    mockMvc
        .perform(confirmRequest())
        .andExpect(status().isUnauthorized())
        .andExpect(jsonPath("$.code").value("UNAUTHORIZED"));

    verifyNoInteractions(reservationService);
  }

  private static MockHttpServletRequestBuilder confirmRequest() {
    return post("/api/reservations/{reservationId}/confirm", RESERVATION_ID)
        .with(
            org.springframework.security.test.web.servlet.request
                .SecurityMockMvcRequestPostProcessors.csrf());
  }
}
