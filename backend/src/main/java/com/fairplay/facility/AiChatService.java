package com.fairplay.facility;

import com.fairplay.facility.dto.AiChatRequest;
import com.fairplay.facility.dto.AiChatResponse;
import com.fairplay.facility.dto.FacilityListResponse;
import com.fairplay.facility.dto.FacilitySummaryResponse;
import com.fairplay.facility.dto.RuleAnswerResponse;
import com.fairplay.facility.dto.SearchFacilitiesRequest;
import com.fairplay.global.error.BusinessException;
import com.fairplay.global.error.ErrorCode;
import com.fairplay.global.error.InvalidInputData;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.List;
import java.util.regex.Pattern;
import org.springframework.stereotype.Service;

/**
 * AI 대화 (docs/api-spec.md POST /api/ai/chat). LLM은 도구와 인자만 고르고, 문구와 시설 정보는 여기서 만든다.
 *
 * <p>{@code @Transactional}을 붙이지 않는다. 외부 호출이 최대 수십 초라 트랜잭션 안에 두면 DB 연결을 붙잡는다.
 */
@Service
class AiChatService {

  /** 슬롯이 있는 범위: 오늘 ~ +7일 (docs/api-spec.md 4번). */
  private static final int DAYS_AHEAD = 7;

  private static final int MAX_ITEMS = 5;
  private static final int MAX_QUESTION_LENGTH = 200;

  private static final Pattern TIME_FROM = Pattern.compile("([01][0-9]|2[0-3]):[0-5][0-9]");
  private static final Pattern TIME_TO = Pattern.compile("([01][0-9]|2[0-3]):[0-5][0-9]|24:00");

  static final String UNSUPPORTED = "빈자리 있는 시설 찾기와 이용 규정을 도와드릴 수 있어요. 언제, 어디서, 어떤 운동을 하시는지 말씀해 주세요";
  static final String OUT_OF_RANGE = "예약은 오늘부터 7일 뒤까지만 볼 수 있어요";
  static final String NO_RESULT = "조건에 맞는 빈자리가 없어요. 날짜나 지역, 종목을 바꿔 보세요";
  static final String WHICH_FACILITY = "어느 시설의 규정이 궁금하신가요? 시설 이름을 알려 주세요";

  private final ToolSelector toolSelector;
  private final PlaceClient placeClient;
  private final FacilityService facilityService;
  private final FacilitySlotReader facilitySlotReader;
  private final FacilitySearchReader facilitySearchReader;
  private final RuleService ruleService;

  AiChatService(
      ToolSelector toolSelector,
      PlaceClient placeClient,
      FacilityService facilityService,
      FacilitySlotReader facilitySlotReader,
      FacilitySearchReader facilitySearchReader,
      RuleService ruleService) {
    this.toolSelector = toolSelector;
    this.placeClient = placeClient;
    this.facilityService = facilityService;
    this.facilitySlotReader = facilitySlotReader;
    this.facilitySearchReader = facilitySearchReader;
    this.ruleService = ruleService;
  }

  AiChatResponse chat(Long userId, AiChatRequest request) {
    if ((request.lat() == null) != (request.lng() == null)) {
      String field = request.lat() == null ? "lat" : "lng";
      throw new BusinessException(
          ErrorCode.INVALID_INPUT,
          new InvalidInputData(
              List.of(
                  new InvalidInputData.FieldMessage(field, ErrorCode.INVALID_INPUT.getMessage()))));
    }
    AiChatResponse.Facility context =
        request.facilityId() == null
            ? null
            : new AiChatResponse.Facility(
                request.facilityId(),
                facilityService.getFacility(userId, request.facilityId()).name());
    LocalDate today = facilitySlotReader.findDbToday();
    return toolSelector
        .select(
            new ToolSelector.Question(
                today,
                context == null ? null : context.name(),
                facilitySearchReader.findAllSports(),
                request.history(),
                request.message()))
        .map(
            selection ->
                switch (selection) {
                  case ToolSelector.Selection.Search search ->
                      search(userId, request, today, search);
                  case ToolSelector.Selection.Rules rules -> rules(userId, request, context, rules);
                })
        .orElseGet(() -> AiChatResponse.notice(UNSUPPORTED, null, List.of()));
  }

  private AiChatResponse search(
      Long userId,
      AiChatRequest request,
      LocalDate today,
      ToolSelector.Selection.Search selection) {
    LocalDate date = parseDate(selection.date(), today);
    String timeFrom = matching(selection.timeFrom(), TIME_FROM);
    String timeTo = matching(selection.timeTo(), TIME_TO);
    if (timeFrom != null && timeTo != null && timeFrom.compareTo(timeTo) >= 0) {
      timeFrom = null;
      timeTo = null;
    }
    AiChatResponse.Search search =
        new AiChatResponse.Search(date, selection.place(), selection.sport(), timeFrom, timeTo);
    if (date.isBefore(today) || date.isAfter(today.plusDays(DAYS_AHEAD))) {
      return AiChatResponse.notice(OUT_OF_RANGE, search, List.of());
    }

    Double lat = request.lat();
    Double lng = request.lng();
    if (selection.place() != null) {
      List<PlaceClient.Place> places = placeClient.find(selection.place());
      if (places.isEmpty()) {
        return AiChatResponse.notice(
            "'" + selection.place() + "' 위치를 찾지 못했어요. 구나 동 이름으로 다시 말씀해 주세요", search, List.of());
      }
      if (places.size() > 1) {
        return AiChatResponse.notice(
            "'" + selection.place() + "'은 여러 곳에 있어요. 어느 구인가요?",
            search,
            places.stream().map(place -> place.district() + " " + selection.place()).toList());
      }
      lat = places.get(0).lat();
      lng = places.get(0).lng();
    }

    List<FacilitySummaryResponse> items =
        facilityService
            .search(
                userId,
                new SearchFacilitiesRequest(
                    null,
                    selection.sport(),
                    date,
                    true,
                    timeFrom,
                    timeTo,
                    lat,
                    lng,
                    null,
                    null,
                    false))
            .items()
            .stream()
            .limit(MAX_ITEMS)
            .toList();
    if (items.isEmpty()) {
      return AiChatResponse.notice(NO_RESULT, search, List.of());
    }
    return AiChatResponse.facilities("가까운 " + items.size() + "곳에 빈자리가 있어요", search, items);
  }

  private AiChatResponse rules(
      Long userId,
      AiChatRequest request,
      AiChatResponse.Facility context,
      ToolSelector.Selection.Rules selection) {
    AiChatResponse.Facility facility = context;
    String name = selection.facilityName();
    if (name != null && (context == null || !context.name().contains(name))) {
      FacilityListResponse found =
          facilityService.search(
              userId,
              new SearchFacilitiesRequest(
                  name, null, null, false, null, null, null, null, null, null, false));
      List<FacilitySummaryResponse> exact =
          found.items().stream().filter(item -> item.name().equals(name)).toList();
      List<FacilitySummaryResponse> candidates = exact.isEmpty() ? found.items() : exact;
      if (candidates.isEmpty()) {
        return AiChatResponse.notice(
            "'" + name + "' 시설을 찾지 못했어요. 시설 이름을 다시 알려 주세요", null, List.of());
      }
      // 이름이 같은 시설은 이름으로 되물어도 구분할 수 없어 첫 번째를 쓴다
      List<String> names = candidates.stream().map(FacilitySummaryResponse::name).distinct().toList();
      if (names.size() > 1) {
        return AiChatResponse.notice(
            "어느 시설인가요?",
            null,
            names.stream().limit(MAX_ITEMS).toList());
      }
      facility =
          new AiChatResponse.Facility(candidates.get(0).facilityId(), candidates.get(0).name());
    }
    if (facility == null) {
      return AiChatResponse.notice(WHICH_FACILITY, null, List.of());
    }
    String question = selection.question() == null ? request.message() : selection.question();
    if (question.length() > MAX_QUESTION_LENGTH) {
      question = question.substring(0, MAX_QUESTION_LENGTH);
    }
    RuleAnswerResponse answer = ruleService.ask(facility.facilityId(), question);
    return AiChatResponse.rule(facility.name() + " 이용 규정이에요", facility, answer);
  }

  private static LocalDate parseDate(String value, LocalDate today) {
    if (value == null) {
      return today;
    }
    try {
      return LocalDate.parse(value);
    } catch (DateTimeParseException e) {
      return today;
    }
  }

  private static String matching(String value, Pattern pattern) {
    return value != null && pattern.matcher(value).matches() ? value : null;
  }
}
