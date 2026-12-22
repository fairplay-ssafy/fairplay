package com.fairplay.facility;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.authentication;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fairplay.facility.dto.FacilityListResponse;
import com.fairplay.facility.dto.FacilitySummaryResponse;
import com.fairplay.global.config.ClockConfig;
import com.fairplay.global.config.SecurityConfig;
import com.fairplay.global.config.ServerTimeHeaderFilter;
import com.fairplay.user.LoginUser;
import com.fairplay.user.SessionLogin;
import java.time.LocalDate;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

@WebMvcTest(FacilityController.class)
@Import({ClockConfig.class, ServerTimeHeaderFilter.class, SecurityConfig.class, SessionLogin.class})
class FacilityControllerTest {

  private static final Long USER_ID = 17L;

  @Autowired MockMvc mockMvc;
  @MockitoBean FacilityService facilityService;

  @Test
  @DisplayName("검색하면 200과 count, 명세의 항목 필드 9개를 준다")
  void returnsItems() throws Exception {
    given(facilityService.search(any(), any(), any(), any()))
        .willReturn(
            new FacilityListResponse(
                1,
                List.of(
                    new FacilitySummaryResponse(
                        12L,
                        "응봉공원 테니스장",
                        "성동구",
                        List.of("테니스장", "풋살장"),
                        37.5521,
                        127.0321,
                        3,
                        0,
                        true))));

    mockMvc
        .perform(get("/api/facilities").with(login()))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.code").value("OK"))
        .andExpect(jsonPath("$.data.length()").value(2))
        .andExpect(jsonPath("$.data.count").value(1))
        .andExpect(jsonPath("$.data.items.length()").value(1))
        .andExpect(jsonPath("$.data.items[0].length()").value(9))
        .andExpect(jsonPath("$.data.items[0].facilityId").value(12))
        .andExpect(jsonPath("$.data.items[0].name").value("응봉공원 테니스장"))
        .andExpect(jsonPath("$.data.items[0].areaName").value("성동구"))
        .andExpect(jsonPath("$.data.items[0].sports[0]").value("테니스장"))
        .andExpect(jsonPath("$.data.items[0].sports[1]").value("풋살장"))
        .andExpect(jsonPath("$.data.items[0].lat").value(37.5521))
        .andExpect(jsonPath("$.data.items[0].lng").value(127.0321))
        .andExpect(jsonPath("$.data.items[0].availableSlotCount").value(3))
        .andExpect(jsonPath("$.data.items[0].waitingCount").value(0))
        .andExpect(jsonPath("$.data.items[0].favorite").value(true));
  }

  @Test
  @DisplayName("로그인했으면 세션의 userId와 q·sport·date를 그대로 넘긴다")
  void passesParameters() throws Exception {
    given(facilityService.search(any(), any(), any(), any()))
        .willReturn(new FacilityListResponse(0, List.of()));

    mockMvc
        .perform(
            get("/api/facilities")
                .param("q", "성동")
                .param("sport", "테니스장")
                .param("date", "2026-12-24")
                .with(login()))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.data.count").value(0))
        .andExpect(jsonPath("$.data.items.length()").value(0));

    verify(facilityService).search(USER_ID, "성동", "테니스장", LocalDate.parse("2026-12-24"));
  }

  @Test
  @DisplayName("로그인하지 않았으면 401이 아니라 200이고 userId와 빠진 파라미터를 null로 넘긴다")
  void allowsAnonymous() throws Exception {
    given(facilityService.search(any(), any(), any(), any()))
        .willReturn(new FacilityListResponse(0, List.of()));

    mockMvc.perform(get("/api/facilities")).andExpect(status().isOk());

    verify(facilityService).search(null, null, null, null);
  }

  @Test
  @DisplayName("date가 yyyy-MM-dd가 아니면 400 INVALID_INPUT과 파라미터 이름을 주고 검색하지 않는다")
  void rejectsInvalidDate() throws Exception {
    mockMvc
        .perform(get("/api/facilities").param("date", "2026/12/24"))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value("INVALID_INPUT"))
        .andExpect(jsonPath("$.data.fields[0].field").value("date"));

    verifyNoInteractions(facilityService);
  }

  private static RequestPostProcessor login() {
    return authentication(
        UsernamePasswordAuthenticationToken.authenticated(new LoginUser(USER_ID), null, List.of()));
  }
}
