package com.fairplay.facility;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.authentication;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fairplay.facility.dto.CancelPolicyResponse;
import com.fairplay.facility.dto.FacilityDetailResponse;
import com.fairplay.facility.dto.FacilityListResponse;
import com.fairplay.facility.dto.FacilitySummaryResponse;
import com.fairplay.facility.dto.SearchFacilitiesRequest;
import com.fairplay.facility.dto.SlotListResponse;
import com.fairplay.facility.dto.SlotResponse;
import com.fairplay.facility.dto.SlotState;
import com.fairplay.facility.dto.SpaceResponse;
import com.fairplay.global.config.ClockConfig;
import com.fairplay.global.config.SecurityConfig;
import com.fairplay.global.config.ServerTimeHeaderFilter;
import com.fairplay.global.error.BusinessException;
import com.fairplay.global.error.ErrorCode;
import com.fairplay.user.LoginUser;
import com.fairplay.user.SessionLogin;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.ArrayList;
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
  @DisplayName("검색하면 200과 count, 명세의 항목 필드 11개를 준다")
  void returnsItems() throws Exception {
    given(facilityService.search(any(), any()))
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
                        1.2,
                        3,
                        0,
                        true,
                        "/images/facility/12.jpg"))));

    mockMvc
        .perform(get("/api/facilities").with(login()))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.code").value("OK"))
        .andExpect(jsonPath("$.data.length()").value(2))
        .andExpect(jsonPath("$.data.count").value(1))
        .andExpect(jsonPath("$.data.items.length()").value(1))
        .andExpect(jsonPath("$.data.items[0].length()").value(11))
        .andExpect(jsonPath("$.data.items[0].facilityId").value(12))
        .andExpect(jsonPath("$.data.items[0].name").value("응봉공원 테니스장"))
        .andExpect(jsonPath("$.data.items[0].areaName").value("성동구"))
        .andExpect(jsonPath("$.data.items[0].sports[0]").value("테니스장"))
        .andExpect(jsonPath("$.data.items[0].sports[1]").value("풋살장"))
        .andExpect(jsonPath("$.data.items[0].lat").value(37.5521))
        .andExpect(jsonPath("$.data.items[0].lng").value(127.0321))
        .andExpect(jsonPath("$.data.items[0].distanceKm").value(1.2))
        .andExpect(jsonPath("$.data.items[0].availableSlotCount").value(3))
        .andExpect(jsonPath("$.data.items[0].waitingCount").value(0))
        .andExpect(jsonPath("$.data.items[0].favorite").value(true))
        .andExpect(jsonPath("$.data.items[0].imageUrl").value("/images/facility/12.jpg"));
  }

  @Test
  @DisplayName("로그인했으면 세션의 userId와 검색 파라미터를 그대로 넘긴다")
  void passesParameters() throws Exception {
    given(facilityService.search(any(), any())).willReturn(new FacilityListResponse(0, List.of()));

    mockMvc
        .perform(
            get("/api/facilities")
                .param("q", "성동")
                .param("sport", "테니스장")
                .param("date", "2026-12-24")
                .param("available", "true")
                .param("timeFrom", "19:00")
                .param("timeTo", "24:00")
                .param("lat", "37.5521")
                .param("lng", "127.0321")
                .param("radiusKm", "2")
                .param("sort", "distance")
                .param("favorite", "true")
                .with(login()))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.data.count").value(0))
        .andExpect(jsonPath("$.data.items.length()").value(0));

    verify(facilityService)
        .search(
            USER_ID,
            new SearchFacilitiesRequest(
                "성동",
                "테니스장",
                LocalDate.parse("2026-12-24"),
                true,
                "19:00",
                "24:00",
                37.5521,
                127.0321,
                2.0,
                "distance",
                true));
  }

  @Test
  @DisplayName("로그인하지 않았으면 401이 아니라 200이고 userId와 빠진 파라미터를 null(available·favorite은 false)로 넘긴다")
  void allowsAnonymous() throws Exception {
    given(facilityService.search(any(), any())).willReturn(new FacilityListResponse(0, List.of()));

    mockMvc.perform(get("/api/facilities")).andExpect(status().isOk());

    verify(facilityService)
        .search(
            null,
            new SearchFacilitiesRequest(
                null, null, null, false, null, null, null, null, null, null, false));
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

  @Test
  @DisplayName("available이 참·거짓 값이 아니거나 좌표·반경이 숫자가 아니면 400 INVALID_INPUT과 파라미터 이름을 주고 검색하지 않는다")
  void rejectsInvalidSearchParameterTypes() throws Exception {
    for (String parameter : List.of("available", "favorite", "lat", "lng", "radiusKm")) {
      mockMvc
          .perform(get("/api/facilities").param(parameter, "abc"))
          .andExpect(status().isBadRequest())
          .andExpect(jsonPath("$.code").value("INVALID_INPUT"))
          .andExpect(jsonPath("$.data.fields[0].field").value(parameter));
    }

    verifyNoInteractions(facilityService);
  }

  @Test
  @DisplayName("시설 상세를 부르면 200과 명세의 필드 20개를 명세 순서대로 주고, 비어 있는 값은 키를 두고 null이다")
  void returnsDetail() throws Exception {
    given(facilityService.getFacility(USER_ID, 12L)).willReturn(detail());

    String body =
        mockMvc
            .perform(get("/api/facilities/12").with(login()))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.code").value("OK"))
            .andExpect(jsonPath("$.data.length()").value(20))
            .andExpect(jsonPath("$.data.facilityId").value(12))
            .andExpect(jsonPath("$.data.name").value("응봉공원 테니스장"))
            .andExpect(jsonPath("$.data.areaName").value("성동구"))
            .andExpect(jsonPath("$.data.displayAddress").value("성동구 응봉공원 테니스장"))
            .andExpect(jsonPath("$.data.lat").value(37.5521))
            .andExpect(jsonPath("$.data.lng").value(127.0321))
            .andExpect(jsonPath("$.data.distanceKm").isEmpty())
            .andExpect(jsonPath("$.data.phone").value("02-000-0000"))
            .andExpect(jsonPath("$.data.imageUrl").isEmpty())
            .andExpect(jsonPath("$.data.payType").value("PAID"))
            .andExpect(jsonPath("$.data.targetInfo").value("제한없음"))
            .andExpect(jsonPath("$.data.todayOpenTime").value("06:00"))
            .andExpect(jsonPath("$.data.todayCloseTime").value("24:00"))
            .andExpect(jsonPath("$.data.minPrice").value(6000))
            .andExpect(jsonPath("$.data.favorite").value(true))
            .andExpect(jsonPath("$.data.spaces.length()").value(1))
            .andExpect(jsonPath("$.data.spaces[0].length()").value(4))
            .andExpect(jsonPath("$.data.spaces[0].spaceId").value(31))
            .andExpect(jsonPath("$.data.spaces[0].spaceNo").value(1))
            .andExpect(jsonPath("$.data.spaces[0].name").value("테니스장1"))
            .andExpect(jsonPath("$.data.spaces[0].sport").value("테니스장"))
            .andExpect(jsonPath("$.data.info.feeNote").value("감면 대상은 서울시 공공서비스예약 기준"))
            .andExpect(jsonPath("$.data.cancelPolicy.hoursBefore").value(1))
            .andExpect(jsonPath("$.data.cancelPolicy.refund").value("FULL"))
            .andExpect(jsonPath("$.data.sourceUrl").value("https://yeyak.seoul.go.kr/test"))
            .andExpect(jsonPath("$.data.sourceUpdatedAt").value("2026-12-07"))
            .andReturn()
            .getResponse()
            .getContentAsString();

    List<String> keys = new ArrayList<>();
    new ObjectMapper().readTree(body).get("data").fieldNames().forEachRemaining(keys::add);
    assertThat(keys)
        .containsExactly(
            "facilityId",
            "name",
            "areaName",
            "displayAddress",
            "lat",
            "lng",
            "distanceKm",
            "phone",
            "imageUrl",
            "payType",
            "targetInfo",
            "todayOpenTime",
            "todayCloseTime",
            "minPrice",
            "favorite",
            "spaces",
            "info",
            "cancelPolicy",
            "sourceUrl",
            "sourceUpdatedAt");
  }

  @Test
  @DisplayName("로그인하지 않고 시설 상세를 부르면 401이 아니라 200이고 userId를 null로 넘긴다")
  void allowsAnonymousDetail() throws Exception {
    given(facilityService.getFacility(isNull(), anyLong())).willReturn(detail());

    mockMvc.perform(get("/api/facilities/12")).andExpect(status().isOk());

    verify(facilityService).getFacility(null, 12L);
  }

  @Test
  @DisplayName("없는 시설이면 404 NOT_FOUND를 준다")
  void returnsNotFound() throws Exception {
    given(facilityService.getFacility(any(), anyLong()))
        .willThrow(new BusinessException(ErrorCode.NOT_FOUND));

    mockMvc
        .perform(get("/api/facilities/999"))
        .andExpect(status().isNotFound())
        .andExpect(jsonPath("$.code").value("NOT_FOUND"));
  }

  @Test
  @DisplayName("시설 id가 숫자가 아니면 400 INVALID_INPUT과 파라미터 이름을 주고 조회하지 않는다")
  void rejectsNonNumericFacilityId() throws Exception {
    mockMvc
        .perform(get("/api/facilities/abc"))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value("INVALID_INPUT"))
        .andExpect(jsonPath("$.data.fields[0].field").value("facilityId"));

    verifyNoInteractions(facilityService);
  }

  @Test
  @DisplayName("슬롯 목록을 부르면 200과 facilityId·spaceId·date·items를 주고, 슬롯 필드 10개를 명세 순서대로 준다")
  void returnsSlots() throws Exception {
    given(facilityService.getSlots(USER_ID, 12L, 31L, LocalDate.parse("2026-12-05")))
        .willReturn(
            new SlotListResponse(
                12L,
                31L,
                LocalDate.parse("2026-12-05"),
                List.of(
                    new SlotResponse(
                        508L,
                        OffsetDateTime.parse("2026-12-05T20:00:00+09:00"),
                        OffsetDateTime.parse("2026-12-05T22:00:00+09:00"),
                        6000,
                        SlotState.MY_WAITLIST,
                        4,
                        null,
                        77L,
                        4,
                        3))));

    String body =
        mockMvc
            .perform(
                get("/api/facilities/12/slots")
                    .param("spaceId", "31")
                    .param("date", "2026-12-05")
                    .with(login()))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.code").value("OK"))
            .andExpect(jsonPath("$.data.length()").value(4))
            .andExpect(jsonPath("$.data.facilityId").value(12))
            .andExpect(jsonPath("$.data.spaceId").value(31))
            .andExpect(jsonPath("$.data.date").value("2026-12-05"))
            .andExpect(jsonPath("$.data.items.length()").value(1))
            .andExpect(jsonPath("$.data.items[0].slotId").value(508))
            .andExpect(jsonPath("$.data.items[0].startAt").value("2026-12-05T20:00:00+09:00"))
            .andExpect(jsonPath("$.data.items[0].endAt").value("2026-12-05T22:00:00+09:00"))
            .andExpect(jsonPath("$.data.items[0].price").value(6000))
            .andExpect(jsonPath("$.data.items[0].state").value("MY_WAITLIST"))
            .andExpect(jsonPath("$.data.items[0].waitingCount").value(4))
            .andExpect(jsonPath("$.data.items[0].myReservationId").isEmpty())
            .andExpect(jsonPath("$.data.items[0].myWaitlistId").value(77))
            .andExpect(jsonPath("$.data.items[0].myRank").value(4))
            .andExpect(jsonPath("$.data.items[0].myAhead").value(3))
            .andReturn()
            .getResponse()
            .getContentAsString();

    List<String> keys = new ArrayList<>();
    new ObjectMapper()
        .readTree(body)
        .get("data")
        .get("items")
        .get(0)
        .fieldNames()
        .forEachRemaining(keys::add);
    assertThat(keys)
        .containsExactly(
            "slotId",
            "startAt",
            "endAt",
            "price",
            "state",
            "waitingCount",
            "myReservationId",
            "myWaitlistId",
            "myRank",
            "myAhead");
  }

  @Test
  @DisplayName("로그인하지 않고 파라미터 없이 슬롯 목록을 부르면 401이 아니라 200이고 userId·spaceId·date를 null로 넘긴다")
  void allowsAnonymousSlots() throws Exception {
    given(facilityService.getSlots(isNull(), anyLong(), isNull(), isNull()))
        .willReturn(new SlotListResponse(12L, null, LocalDate.parse("2026-12-05"), List.of()));

    mockMvc
        .perform(get("/api/facilities/12/slots"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.data.spaceId").isEmpty())
        .andExpect(jsonPath("$.data.items.length()").value(0));

    verify(facilityService).getSlots(null, 12L, null, null);
  }

  @Test
  @DisplayName(
      "슬롯 목록의 date가 yyyy-MM-dd가 아니거나 spaceId가 숫자가 아니면 400 INVALID_INPUT과 파라미터 이름을 주고 조회하지 않는다")
  void rejectsInvalidSlotParameters() throws Exception {
    mockMvc
        .perform(get("/api/facilities/12/slots").param("date", "2026/12/05"))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value("INVALID_INPUT"))
        .andExpect(jsonPath("$.data.fields[0].field").value("date"));
    mockMvc
        .perform(get("/api/facilities/12/slots").param("spaceId", "abc"))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.data.fields[0].field").value("spaceId"));
    mockMvc
        .perform(get("/api/facilities/abc/slots"))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.data.fields[0].field").value("facilityId"));

    verifyNoInteractions(facilityService);
  }

  @Test
  @DisplayName("서비스가 NOT_FOUND를 던지면 슬롯 목록은 404 NOT_FOUND다")
  void returnsSlotsNotFound() throws Exception {
    given(facilityService.getSlots(any(), anyLong(), any(), any()))
        .willThrow(new BusinessException(ErrorCode.NOT_FOUND));

    mockMvc
        .perform(get("/api/facilities/999/slots").param("spaceId", "1"))
        .andExpect(status().isNotFound())
        .andExpect(jsonPath("$.code").value("NOT_FOUND"));
  }

  private static FacilityDetailResponse detail() throws Exception {
    return new FacilityDetailResponse(
        12L,
        "응봉공원 테니스장",
        "성동구",
        "성동구 응봉공원 테니스장",
        37.5521,
        127.0321,
        null,
        "02-000-0000",
        null,
        "PAID",
        "제한없음",
        "06:00",
        "24:00",
        6000,
        true,
        List.of(new SpaceResponse(31L, 1, "테니스장1", "테니스장")),
        new ObjectMapper().readTree("{\"feeNote\":\"감면 대상은 서울시 공공서비스예약 기준\"}"),
        new CancelPolicyResponse(1, "FULL"),
        "https://yeyak.seoul.go.kr/test",
        LocalDate.parse("2026-12-07"));
  }

  private static RequestPostProcessor login() {
    return authentication(
        UsernamePasswordAuthenticationToken.authenticated(new LoginUser(USER_ID), null, List.of()));
  }
}
