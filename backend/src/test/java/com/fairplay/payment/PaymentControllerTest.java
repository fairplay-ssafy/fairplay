package com.fairplay.payment;

import static org.mockito.ArgumentMatchers.*;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import com.fairplay.global.config.*;
import com.fairplay.payment.domain.PaymentStatus;
import com.fairplay.payment.dto.*;
import com.fairplay.reservation.domain.ReservationStatus;
import com.fairplay.user.*;
import java.util.List;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

@WebMvcTest(PaymentController.class)
@Import({ClockConfig.class, ServerTimeHeaderFilter.class, SecurityConfig.class, SessionLogin.class})
class PaymentControllerTest {
  @Autowired MockMvc mvc;
  @MockitoBean PaymentService service;
  @MockitoBean PaymentQueryService query;

  String valid(String scenario) {
    return "{\"scenario\":\""
        + scenario
        + "\",\"idempotencyKey\":\"3f2b6c1e-8d2a-4c7f-9a51-2e0b7d3f9c10\"}";
  }

  org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder request(String body) {
    return post("/api/reservations/1/payments")
        .contentType(MediaType.APPLICATION_JSON)
        .content(body)
        .with(csrf())
        .with(
            authentication(
                UsernamePasswordAuthenticationToken.authenticated(
                    new LoginUser(17L), null, List.of())));
  }

  @Test
  @DisplayName("승인 응답은 명세의 세 필드와 OK를 반환한다")
  void approval() throws Exception {
    given(service.pay(eq(17L), eq(1L), any()))
        .willReturn(
            new PaymentResponse(41L, PaymentStatus.APPROVED, ReservationStatus.CONFIRMED, null));
    mvc.perform(request(valid("APPROVE")))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.code").value("OK"))
        .andExpect(jsonPath("$.data.length()").value(3))
        .andExpect(jsonPath("$.data.paymentId").value(41))
        .andExpect(jsonPath("$.data.status").value("APPROVED"))
        .andExpect(jsonPath("$.data.reservationStatus").value("CONFIRMED"));
  }

  @Test
  @DisplayName("지원하지 않는 입력은 scenario 필드 오류를 반환한다")
  void delay() throws Exception {
    mvc.perform(request(valid("INVALID")))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value("INVALID_INPUT"))
        .andExpect(jsonPath("$.data.fields[0].field").value("scenario"));
    verifyNoInteractions(service);
  }

  @Test
  @DisplayName("지연 결제는 PENDING과 202를 반환한다")
  void pending() throws Exception {
    given(service.pay(eq(17L), eq(1L), any()))
        .willReturn(
            new PaymentResponse(
                43L,
                PaymentStatus.PENDING,
                ReservationStatus.HELD,
                java.time.OffsetDateTime.parse("2026-12-22T16:00:00+09:00")));
    mvc.perform(request(valid("DELAY")))
        .andExpect(status().isAccepted())
        .andExpect(jsonPath("$.data.status").value("PENDING"))
        .andExpect(jsonPath("$.data.paymentId").value(43));
  }

  @Test
  @DisplayName("미로그인 요청은 401이다")
  void anonymous() throws Exception {
    mvc.perform(
            post("/api/reservations/1/payments")
                .with(csrf())
                .contentType(MediaType.APPLICATION_JSON)
                .content(valid("APPROVE")))
        .andExpect(status().isUnauthorized());
    verifyNoInteractions(service);
  }

  @Test
  @DisplayName("로그인 후 CSRF가 없으면 403이다")
  void noCsrf() throws Exception {
    mvc.perform(
            post("/api/reservations/1/payments")
                .with(
                    authentication(
                        UsernamePasswordAuthenticationToken.authenticated(
                            new LoginUser(17L), null, List.of())))
                .contentType(MediaType.APPLICATION_JSON)
                .content(valid("APPROVE")))
        .andExpect(status().isForbidden());
    verifyNoInteractions(service);
  }
}
