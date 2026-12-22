package com.fairplay.facility;

import com.fairplay.facility.dto.CancelPolicyResponse;
import com.fairplay.facility.dto.FacilityDetailResponse;
import com.fairplay.facility.dto.FacilityListResponse;
import com.fairplay.facility.dto.FacilitySummaryResponse;
import com.fairplay.facility.dto.SpaceResponse;
import com.fairplay.global.error.BusinessException;
import com.fairplay.global.error.ErrorCode;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** 시설 검색과 상세 (docs/api-spec.md 4번 GET /api/facilities, GET /api/facilities/{facilityId}). */
@Service
public class FacilityService {

  private final FacilitySearchReader facilitySearchReader;
  private final FacilityDetailReader facilityDetailReader;
  private final int cancelDeadlineMinutes;

  FacilityService(
      FacilitySearchReader facilitySearchReader,
      FacilityDetailReader facilityDetailReader,
      @Value("${fairplay.cancel.deadline-minutes}") int cancelDeadlineMinutes) {
    this.facilitySearchReader = facilitySearchReader;
    this.facilityDetailReader = facilityDetailReader;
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
