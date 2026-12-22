package com.fairplay.facility;

import com.fairplay.facility.dto.CancelPolicyResponse;
import com.fairplay.facility.dto.FacilityDetailResponse;
import com.fairplay.facility.dto.FacilityListResponse;
import com.fairplay.facility.dto.FacilitySummaryResponse;
import com.fairplay.facility.dto.SlotListResponse;
import com.fairplay.facility.dto.SlotResponse;
import com.fairplay.facility.dto.SlotState;
import com.fairplay.facility.dto.SpaceResponse;
import com.fairplay.global.error.BusinessException;
import com.fairplay.global.error.ErrorCode;
import com.fairplay.global.error.InvalidInputData;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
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

  private final FacilitySearchReader facilitySearchReader;
  private final FacilityDetailReader facilityDetailReader;
  private final FacilitySlotReader facilitySlotReader;
  private final int cancelDeadlineMinutes;

  FacilityService(
      FacilitySearchReader facilitySearchReader,
      FacilityDetailReader facilityDetailReader,
      FacilitySlotReader facilitySlotReader,
      @Value("${fairplay.cancel.deadline-minutes}") int cancelDeadlineMinutes) {
    this.facilitySearchReader = facilitySearchReader;
    this.facilityDetailReader = facilityDetailReader;
    this.facilitySlotReader = facilitySlotReader;
    this.cancelDeadlineMinutes = cancelDeadlineMinutes;
  }

  /**
   * 시설 이름·자치구·종목 검색과 고른 날짜의 빈자리·대기 요약. 정렬은 시설 id 순이다 (거리순은 #34).
   *
   * <p>두 문장을 한 읽기 트랜잭션에서 읽어, 요약과 종목 목록이 같은 시점의 값이다.
   *
   * @param userId null이면 비로그인이고 favorite은 모두 false다
   * @param q 앞뒤 공백을 지우고 비면 조건 없음. 문자열 전체를 부분 일치로 찾는다 (%, _도 글자 그대로)
   * @param sport 앞뒤 공백을 지우고 비면 조건 없음. space.sport와 정확히 일치
   * @param date null이면 DB의 오늘
   */
  @Transactional(readOnly = true)
  public FacilityListResponse search(Long userId, String q, String sport, LocalDate date) {
    String keyword = blankToNull(q);
    String likePattern = keyword == null ? null : "%" + escapeLike(keyword) + "%";
    List<FacilitySearchReader.Row> rows =
        facilitySearchReader.findSummaries(likePattern, blankToNull(sport), date, userId);
    Map<Long, List<String>> sports =
        facilitySearchReader.findSports(
            rows.stream().map(FacilitySearchReader.Row::facilityId).toList());
    List<FacilitySummaryResponse> items =
        rows.stream()
            .map(row -> toResponse(row, sports.getOrDefault(row.facilityId(), List.of())))
            .toList();
    return new FacilityListResponse(items.size(), items);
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
        null, // 거리 계산은 #34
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
      throw new BusinessException(
          ErrorCode.INVALID_INPUT,
          new InvalidInputData(
              List.of(
                  new InvalidInputData.FieldMessage(
                      "date", ErrorCode.INVALID_INPUT.getMessage()))));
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
        row.availableSlotCount(),
        row.waitingCount(),
        row.favorite());
  }
}
