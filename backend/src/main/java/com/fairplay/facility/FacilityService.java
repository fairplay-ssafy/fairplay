package com.fairplay.facility;

import com.fairplay.facility.dto.CancelPolicyResponse;
import com.fairplay.facility.dto.FacilityDetailResponse;
import com.fairplay.facility.dto.FacilityListResponse;
import com.fairplay.facility.dto.FacilitySummaryResponse;
import com.fairplay.facility.dto.SearchFacilitiesRequest;
import com.fairplay.facility.dto.SlotListResponse;
import com.fairplay.facility.dto.SlotResponse;
import com.fairplay.facility.dto.SlotState;
import com.fairplay.facility.dto.SpaceResponse;
import com.fairplay.global.error.BusinessException;
import com.fairplay.global.error.ErrorCode;
import com.fairplay.global.error.InvalidInputData;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 시설 검색·상세·슬롯 목록 (docs/api-spec.md 4번 GET /api/facilities, GET /api/facilities/{facilityId}, GET
 * /api/facilities/{facilityId}/slots).
 */
@Service
public class FacilityService {

  /** 슬롯 목록 날짜 칩 범위: 오늘 ~ +7일 (docs/api-spec.md 4번). */
  private static final int SLOT_DAYS_AHEAD = 7;

  /** 검색 시간대 "HH:mm" (00:00 ~ 23:59). 자리 수가 고정이라 문자열 비교가 시각 비교와 같다. */
  private static final Pattern TIME_OF_DAY = Pattern.compile("([01][0-9]|2[0-3]):[0-5][0-9]");

  /** timeTo에만 쓸 수 있는 하루의 끝. */
  private static final String END_OF_DAY = "24:00";

  /** 검색 정렬. MVP는 거리순 하나다 (docs/api-spec.md 4번). */
  private static final String SORT_DISTANCE = "distance";

  /** q의 단어 구분. 전각 공백 등 유니코드 공백도 나눈다. */
  private static final Pattern WORD_SEPARATOR = Pattern.compile("(?U)\\s+");

  private final FacilitySearchReader facilitySearchReader;
  private final FacilityDetailReader facilityDetailReader;
  private final FacilitySlotReader facilitySlotReader;
  private final int cancelDeadlineMinutes;
  private final double defaultLat;
  private final double defaultLng;

  FacilityService(
      FacilitySearchReader facilitySearchReader,
      FacilityDetailReader facilityDetailReader,
      FacilitySlotReader facilitySlotReader,
      @Value("${fairplay.cancel.deadline-minutes}") int cancelDeadlineMinutes,
      @Value("${fairplay.search.default-lat}") double defaultLat,
      @Value("${fairplay.search.default-lng}") double defaultLng) {
    this.facilitySearchReader = facilitySearchReader;
    this.facilityDetailReader = facilityDetailReader;
    this.facilitySlotReader = facilitySlotReader;
    this.cancelDeadlineMinutes = cancelDeadlineMinutes;
    this.defaultLat = defaultLat;
    this.defaultLng = defaultLng;
  }

  /** ACTIVE 시설이면 true. 없거나 HIDDEN이면 false다. 다른 도메인이 시설을 확인할 때 쓴다. */
  @Transactional(readOnly = true)
  public boolean existsActiveFacility(Long facilityId) {
    return facilitySlotReader.existsActiveFacility(facilityId);
  }

  /**
   * 시설 검색. 고른 날짜의 빈자리·대기 요약과 거리를 붙여 가까운 순(같으면 시설 id 순)으로 준다.
   *
   * <p>두 문장을 한 읽기 트랜잭션에서 읽어, 요약과 종목 목록이 같은 시점의 값이다. 좌표는 저장하지 않는다.
   *
   * <ul>
   *   <li>q: 앞뒤 공백을 지우고 공백(유니코드 공백 포함)으로 나눈다. 단어가 없으면 조건 없음. 단어마다 시설 이름·자치구·ACTIVE
   *       공간 종목 중 하나에 부분 일치해야 하고(OR), 시설은 모든 단어를 만족해야 한다(AND). 서울 자치구 약칭 단어는 정식 이름으로
   *       바꾼다({@link SeoulDistricts#normalize}). %, _, \도 글자 그대로 찾는다
   *   <li>sport: 앞뒤 공백을 지우고 비면 조건 없음. space.sport와 정확히 일치
   *   <li>date: null이면 DB의 오늘
   *   <li>timeFrom·timeTo: 시작 시각이 timeFrom 이상 timeTo 미만인 슬롯만 요약에 센다. 한쪽만 줘도 적용하고, 시설은 거르지
   *       않는다
   *   <li>available: true면 위 조건의 예약 가능한 슬롯이 있는 시설만
   *   <li>lat·lng: 둘 다 없으면 기본 좌표. distanceKm와 radiusKm의 기준이다
   *   <li>radiusKm: 반올림하기 전 거리가 이 값 이하인 시설만
   *   <li>favorite: true면 본인의 ACTIVE 즐겨찾기 시설만
   * </ul>
   *
   * @param userId null이면 비로그인이고 favorite은 모두 false다
   * @throws BusinessException UNAUTHORIZED — 비로그인인데 favorite이 true
   * @throws BusinessException INVALID_INPUT(fields) — lat·lng 중 하나만 있거나 범위 밖, radiusKm가 0보다 큰 유한한
   *     수가 아님, sort가 distance가 아님, 시간 형식이 HH:mm이 아님(24:00은 timeTo만), timeFrom >= timeTo
   */
  @Transactional(readOnly = true)
  public FacilityListResponse search(Long userId, SearchFacilitiesRequest request) {
    if (request.favorite() && userId == null) {
      throw new BusinessException(ErrorCode.UNAUTHORIZED);
    }
    String timeFrom = blankToNull(request.timeFrom());
    String timeTo = blankToNull(request.timeTo());
    validateSearch(request, timeFrom, timeTo);
    List<String> likePatterns = likePatterns(request.q());
    boolean hasLocation = request.lat() != null;
    List<FacilitySearchReader.Row> rows =
        facilitySearchReader.findSummaries(
            new FacilitySearchReader.Condition(
                likePatterns,
                blankToNull(request.sport()),
                request.date(),
                request.available(),
                timeFrom,
                timeTo,
                hasLocation ? request.lat() : defaultLat,
                hasLocation ? request.lng() : defaultLng,
                request.radiusKm(),
                request.favorite(),
                userId));
    Map<Long, List<String>> sports =
        facilitySearchReader.findSports(
            rows.stream().map(FacilitySearchReader.Row::facilityId).toList());
    List<FacilitySummaryResponse> items =
        rows.stream()
            .map(row -> toResponse(row, sports.getOrDefault(row.facilityId(), List.of())))
            .toList();
    return new FacilityListResponse(items.size(), items);
  }

  private static void validateSearch(
      SearchFacilitiesRequest request, String timeFrom, String timeTo) {
    List<String> invalid = new ArrayList<>();
    Double lat = request.lat();
    Double lng = request.lng();
    // NaN은 어떤 비교도 거짓이라 범위를 벗어난 것으로 걸린다. 경도 -180은 ST_Distance_Sphere가 받지 않는다
    if (lat == null ? lng != null : !(lat >= -90 && lat <= 90)) {
      invalid.add("lat");
    }
    if (lng == null ? lat != null : !(lng > -180 && lng <= 180)) {
      invalid.add("lng");
    }
    Double radiusKm = request.radiusKm();
    if (radiusKm != null && !(radiusKm > 0 && Double.isFinite(radiusKm))) {
      invalid.add("radiusKm");
    }
    String sort = blankToNull(request.sort());
    if (sort != null && !SORT_DISTANCE.equals(sort)) {
      invalid.add("sort");
    }
    boolean validFrom = timeFrom == null || TIME_OF_DAY.matcher(timeFrom).matches();
    boolean validTo =
        timeTo == null || END_OF_DAY.equals(timeTo) || TIME_OF_DAY.matcher(timeTo).matches();
    if (!validFrom) {
      invalid.add("timeFrom");
    }
    if (!validTo
        || (validFrom && timeFrom != null && timeTo != null && timeFrom.compareTo(timeTo) >= 0)) {
      invalid.add("timeTo");
    }
    if (!invalid.isEmpty()) {
      throw invalidInput(invalid);
    }
  }

  private static BusinessException invalidInput(List<String> fields) {
    return new BusinessException(
        ErrorCode.INVALID_INPUT,
        new InvalidInputData(
            fields.stream()
                .map(
                    field ->
                        new InvalidInputData.FieldMessage(
                            field, ErrorCode.INVALID_INPUT.getMessage()))
                .toList()));
  }

  /**
   * 시설 상세 위쪽 정보·공간 목록·시설 정보 탭 내용. 두 문장을 한 읽기 트랜잭션에서 읽는다.
   *
   * <p>ACTIVE 공간이 없어도 200이고 spaces는 빈 목록이다.
   *
   * @param userId null이면 비로그인이고 favorite은 false다
   * @throws BusinessException NOT_FOUND — 없는 시설이거나 HIDDEN 시설
   */
  @Transactional(readOnly = true)
  public FacilityDetailResponse getFacility(Long userId, Long facilityId) {
    FacilityDetailReader.Row row =
        facilityDetailReader
            .findDetail(facilityId, userId)
            .orElseThrow(() -> new BusinessException(ErrorCode.NOT_FOUND));
    List<SpaceResponse> spaces = facilityDetailReader.findSpaces(facilityId);
    return new FacilityDetailResponse(
        row.facilityId(),
        row.name(),
        row.areaName(),
        row.areaName() + " " + row.name(),
        row.lat(),
        row.lng(),
        null, // 상세는 위치 파라미터가 없어 거리를 계산하지 않는다
        row.phone(),
        row.imagePath(),
        row.payType(),
        row.targetInfo(),
        row.todayOpenTime(),
        row.todayCloseTime(),
        row.minPrice(),
        row.favorite(),
        spaces,
        row.info(),
        new CancelPolicyResponse(cancelDeadlineMinutes / 60, CancelPolicyResponse.FULL_REFUND),
        row.sourceUrl(),
        row.sourceUpdatedAt());
  }

  /**
   * 시설의 공간 하나·날짜 하나의 슬롯을 시작 시각 순으로, state와 대기 인원·내 예약·내 대기와 함께 준다. 시설·공간 확인과 슬롯 조회를 한 읽기
   * 트랜잭션에서 한다.
   *
   * <p>날짜 기본값·범위와 지난 슬롯 판정은 DB 시각(CURDATE(), NOW(6))으로 한다. INACTIVE 슬롯은 목록에 없다
   * (adr/33-slot-list-state-and-counts.md).
   *
   * @param userId null이면 비로그인이고 MY_RESERVATION·MY_WAITLIST는 나오지 않는다
   * @param spaceId null이면 ACTIVE 공간 중 공간 번호가 가장 작은 공간. ACTIVE 공간이 없으면 spaceId null, 빈 items
   * @param date null이면 DB의 오늘
   * @throws BusinessException NOT_FOUND — 없거나 HIDDEN 시설, 이 시설의 ACTIVE 공간이 아닌 spaceId
   * @throws BusinessException INVALID_INPUT(fields date) — date가 DB 오늘 ~ +7일 밖
   */
  @Transactional(readOnly = true)
  public SlotListResponse getSlots(Long userId, Long facilityId, Long spaceId, LocalDate date) {
    if (!facilitySlotReader.existsActiveFacility(facilityId)) {
      throw new BusinessException(ErrorCode.NOT_FOUND);
    }
    LocalDate today = facilitySlotReader.findDbToday();
    LocalDate targetDate = date == null ? today : date;
    if (targetDate.isBefore(today) || targetDate.isAfter(today.plusDays(SLOT_DAYS_AHEAD))) {
      throw invalidInput(List.of("date"));
    }
    List<SpaceResponse> spaces = facilityDetailReader.findSpaces(facilityId);
    Long targetSpaceId;
    if (spaceId == null) {
      if (spaces.isEmpty()) {
        return new SlotListResponse(facilityId, null, targetDate, List.of());
      }
      targetSpaceId = spaces.get(0).spaceId(); // findSpaces는 space_no 순이다
    } else if (spaces.stream().anyMatch(space -> space.spaceId().equals(spaceId))) {
      targetSpaceId = spaceId;
    } else {
      throw new BusinessException(ErrorCode.NOT_FOUND);
    }
    List<SlotResponse> items =
        facilitySlotReader.findSlots(targetSpaceId, targetDate, userId).stream()
            .map(FacilityService::toSlotResponse)
            .toList();
    return new SlotListResponse(facilityId, targetSpaceId, targetDate, items);
  }

  /**
   * my* 필드는 state가 그 상태일 때만 채운다. 내 대기가 OFFERED면(불변식 ③대로면 승계 예약이 있어 MY_RESERVATION이 된다)
   * 순번이 없으므로 myRank·myAhead는 null이다.
   */
  private static SlotResponse toSlotResponse(FacilitySlotReader.Row row) {
    SlotState state =
        SlotState.of(
            row.past(), row.myReservationId() != null, row.myWaitlistId() != null, row.available());
    Long myReservationId = state == SlotState.MY_RESERVATION ? row.myReservationId() : null;
    Long myWaitlistId = null;
    Integer myRank = null;
    Integer myAhead = null;
    if (state == SlotState.MY_WAITLIST) {
      myWaitlistId = row.myWaitlistId();
      myAhead = row.myAhead();
      myRank = myAhead == null ? null : myAhead + 1;
    }
    return new SlotResponse(
        row.slotId(),
        row.startAt(),
        row.endAt(),
        row.price(),
        state,
        row.waitingCount(),
        myReservationId,
        myWaitlistId,
        myRank,
        myAhead);
  }

  /**
   * q를 단어별 LIKE 패턴(이스케이프하고 %로 감싼 값)으로 바꾼다. 정규화 뒤 같은 단어는 한 번만 넣는다. q가 null이거나 공백뿐이면 빈 목록이다.
   */
  static List<String> likePatterns(String q) {
    if (q == null || q.isBlank()) {
      return List.of();
    }
    return Arrays.stream(WORD_SEPARATOR.split(q.strip()))
        .filter(word -> !word.isEmpty())
        .map(SeoulDistricts::normalize)
        .distinct()
        .map(word -> "%" + escapeLike(word) + "%")
        .toList();
  }

  /** LIKE의 이스케이프 문자 \와 와일드카드 %, _를 글자 그대로 찾게 바꾼다. \를 먼저 바꿔야 두 번 이스케이프되지 않는다. */
  static String escapeLike(String value) {
    return value.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_");
  }

  private static String blankToNull(String value) {
    if (value == null) {
      return null;
    }
    String trimmed = value.strip();
    return trimmed.isEmpty() ? null : trimmed;
  }

  private static FacilitySummaryResponse toResponse(
      FacilitySearchReader.Row row, List<String> sports) {
    return new FacilitySummaryResponse(
        row.facilityId(),
        row.name(),
        row.areaName(),
        sports,
        row.lat(),
        row.lng(),
        Math.round(row.distanceMeters() / 100) / 10.0, // km, 소수 1자리
        row.availableSlotCount(),
        row.waitingCount(),
        row.favorite(),
        row.imagePath());
  }
}
