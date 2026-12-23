package com.fairplay.facility;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

import com.fairplay.facility.dto.AiChatRequest;
import com.fairplay.facility.dto.AiChatResponse;
import com.fairplay.facility.dto.FacilityDetailResponse;
import com.fairplay.facility.dto.FacilityListResponse;
import com.fairplay.facility.dto.FacilitySummaryResponse;
import com.fairplay.facility.dto.RuleAnswerResponse;
import com.fairplay.facility.dto.SearchFacilitiesRequest;
import com.fairplay.global.error.BusinessException;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import java.util.stream.LongStream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

class AiChatServiceTest {

  private static final LocalDate TODAY = LocalDate.of(2026, 12, 23);

  private final ToolSelector toolSelector = mock(ToolSelector.class);
  private final PlaceClient placeClient = mock(PlaceClient.class);
  private final FacilityService facilityService = mock(FacilityService.class);
  private final FacilitySlotReader slotReader = mock(FacilitySlotReader.class);
  private final FacilitySearchReader searchReader = mock(FacilitySearchReader.class);
  private final RuleService ruleService = mock(RuleService.class);
  private final AiChatService service =
      new AiChatService(
          toolSelector, placeClient, facilityService, slotReader, searchReader, ruleService);

  @BeforeEach
  void today() {
    given(slotReader.findDbToday()).willReturn(TODAY);
    given(searchReader.findAllSports()).willReturn(List.of("테니스장"));
  }

  @Test
  @DisplayName("지역 좌표에서 가까운 빈자리 시설을 최대 5곳 준다")
  void searchesNearPlace() {
    selects(new ToolSelector.Selection.Search("2026-12-24", "역삼동", "테니스장", "18:00", null));
    given(placeClient.find("역삼동")).willReturn(List.of(new PlaceClient.Place("강남구", 37.5, 127.03)));
    givenFacilities(LongStream.rangeClosed(1, 7).mapToObj(id -> summary(id, "시설" + id)).toList());

    AiChatResponse response = service.chat(1L, ask("내일 저녁 역삼동 테니스", null));

    assertThat(response.type()).isEqualTo(AiChatResponse.Type.FACILITIES);
    assertThat(response.items()).hasSize(5);
    assertThat(response.message()).isEqualTo("가까운 5곳에 빈자리가 있어요");
    ArgumentCaptor<SearchFacilitiesRequest> captor =
        ArgumentCaptor.forClass(SearchFacilitiesRequest.class);
    verify(facilityService).search(any(), captor.capture());
    assertThat(captor.getValue())
        .isEqualTo(
            new SearchFacilitiesRequest(
                null,
                "테니스장",
                TODAY.plusDays(1),
                true,
                "18:00",
                null,
                37.5,
                127.03,
                null,
                null,
                false));
  }

  @Test
  @DisplayName("같은 이름이 여러 구에 있으면 검색하지 않고 되묻는다")
  void asksWhichDistrict() {
    selects(new ToolSelector.Selection.Search(null, "신사동", null, null, null));
    given(placeClient.find("신사동"))
        .willReturn(
            List.of(
                new PlaceClient.Place("강남구", 37.5, 127.0),
                new PlaceClient.Place("은평구", 37.6, 126.9)));

    AiChatResponse response = service.chat(1L, ask("신사동 테니스", null));

    assertThat(response.type()).isEqualTo(AiChatResponse.Type.NOTICE);
    assertThat(response.choices()).containsExactly("강남구 신사동", "은평구 신사동");
    verify(facilityService, never()).search(any(), any());
  }

  @Test
  @DisplayName("오늘부터 7일 밖의 날짜는 안내한다")
  void rejectsDateOutOfRange() {
    selects(new ToolSelector.Selection.Search("2027-01-05", null, null, null, null));

    AiChatResponse response = service.chat(1L, ask("1월 5일 테니스", null));

    assertThat(response.message()).isEqualTo(AiChatService.OUT_OF_RANGE);
    verify(facilityService, never()).search(any(), any());
  }

  @Test
  @DisplayName("도구를 부르지 않는 요청은 안내 문구만 준다")
  void unsupported() {
    given(toolSelector.select(any())).willReturn(Optional.empty());

    AiChatResponse response = service.chat(1L, ask("코드 짜 줘", null));

    assertThat(response.type()).isEqualTo(AiChatResponse.Type.NOTICE);
    assertThat(response.message()).isEqualTo(AiChatService.UNSUPPORTED);
  }

  @Test
  @DisplayName("시설 페이지의 규정 질문은 그 시설의 규정 확인 결과를 그대로 준다")
  void rulesOfContextFacility() {
    FacilityDetailResponse detail = mock(FacilityDetailResponse.class);
    given(detail.name()).willReturn("서울숲 테니스장");
    given(facilityService.getFacility(1L, 25L)).willReturn(detail);
    selects(new ToolSelector.Selection.Rules(null, "취소는 언제까지?"));
    RuleAnswerResponse answer = new RuleAnswerResponse.Unanswered("02-000-0000");
    given(ruleService.ask(25L, "취소는 언제까지?")).willReturn(answer);

    AiChatResponse response = service.chat(1L, ask("취소는 언제까지?", 25L));

    assertThat(response.type()).isEqualTo(AiChatResponse.Type.RULE);
    assertThat(response.rule()).isSameAs(answer);
    assertThat(response.facility()).isEqualTo(new AiChatResponse.Facility(25L, "서울숲 테니스장"));
  }

  @Test
  @DisplayName("이름으로 찾은 시설이 여럿이면 되묻는다")
  void asksWhichFacility() {
    selects(new ToolSelector.Selection.Rules("한강", "환불돼요?"));
    givenFacilities(List.of(summary(1L, "망원한강테니스장"), summary(2L, "잠원한강테니스장")));

    AiChatResponse response = service.chat(1L, ask("한강 테니스장 환불", null));

    assertThat(response.choices()).containsExactly("망원한강테니스장", "잠원한강테니스장");
    verify(ruleService, never()).ask(any(), any());
  }

  @Test
  @DisplayName("이름이 같은 시설뿐이면 되묻지 않고 첫 번째의 규정을 확인한다")
  void sameNameFacilities() {
    selects(new ToolSelector.Selection.Rules("보라매공원", "환불돼요?"));
    givenFacilities(List.of(summary(20L, "보라매공원"), summary(21L, "보라매공원")));
    given(ruleService.ask(20L, "환불돼요?"))
        .willReturn(new RuleAnswerResponse.Unanswered((String) null));

    AiChatResponse response = service.chat(1L, ask("보라매공원 환불", null));

    assertThat(response.facility().facilityId()).isEqualTo(20L);
    assertThat(response.choices()).isEmpty();
  }

  @Test
  @DisplayName("좌표가 하나만 오면 400 INVALID_INPUT이고 LLM을 부르지 않는다")
  void rejectsSingleCoordinate() {
    assertThatThrownBy(
            () -> service.chat(1L, new AiChatRequest("테니스", null, 37.5, null, List.of())))
        .isInstanceOf(BusinessException.class);
    verify(toolSelector, never()).select(any());
  }

  private void selects(ToolSelector.Selection selection) {
    given(toolSelector.select(any())).willReturn(Optional.of(selection));
  }

  private void givenFacilities(List<FacilitySummaryResponse> items) {
    given(facilityService.search(any(), any()))
        .willReturn(new FacilityListResponse(items.size(), items));
  }

  private static AiChatRequest ask(String message, Long facilityId) {
    return new AiChatRequest(message, facilityId, null, null, List.of());
  }

  private static FacilitySummaryResponse summary(Long id, String name) {
    return new FacilitySummaryResponse(
        id, name, "성동구", List.of("테니스장"), 37.5, 127.0, 1.0, 1, 0, false, null);
  }
}
