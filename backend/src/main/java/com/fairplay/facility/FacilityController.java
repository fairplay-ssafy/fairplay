package com.fairplay.facility;

import com.fairplay.facility.dto.FacilityDetailResponse;
import com.fairplay.facility.dto.FacilityListResponse;
import com.fairplay.facility.dto.SearchFacilitiesRequest;
import com.fairplay.facility.dto.SlotListResponse;
import com.fairplay.global.response.ApiResponse;
import com.fairplay.user.LoginUser;
import java.time.LocalDate;
import lombok.RequiredArgsConstructor;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequiredArgsConstructor
public class FacilityController {

  private final FacilityService facilityService;

  /**
   * GET /api/facilities — 시설 검색 (docs/api-spec.md 4번). 로그인 없이도 조회한다 (SecurityConfig permitAll).
   *
   * <p>date가 yyyy-MM-dd가 아니거나 available·favorite이 참·거짓 값이 아니거나 lat·lng·radiusKm가 숫자가 아니면 400
   * INVALID_INPUT이다. 비로그인으로 favorite=true면 401 UNAUTHORIZED다. 나머지 입력 검증은 {@link
   * FacilityService#search}.
   */
  @GetMapping("/api/facilities")
  public ApiResponse<FacilityListResponse> search(
      @AuthenticationPrincipal LoginUser user,
      @RequestParam(required = false) String q,
      @RequestParam(required = false) String sport,
      @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate date,
      @RequestParam(defaultValue = "false") boolean available,
      @RequestParam(required = false) String timeFrom,
      @RequestParam(required = false) String timeTo,
      @RequestParam(required = false) Double lat,
      @RequestParam(required = false) Double lng,
      @RequestParam(required = false) Double radiusKm,
      @RequestParam(required = false) String sort,
      @RequestParam(defaultValue = "false") boolean favorite) {
    Long userId = user == null ? null : user.userId();
    SearchFacilitiesRequest request =
        new SearchFacilitiesRequest(
            q, sport, date, available, timeFrom, timeTo, lat, lng, radiusKm, sort, favorite);
    return ApiResponse.ok(facilityService.search(userId, request));
  }

  /**
   * GET /api/facilities/{facilityId} — 시설 상세 · 시설 정보 (docs/api-spec.md 4번). 로그인 없이도 조회한다
   * (SecurityConfig permitAll). 없거나 HIDDEN이면 404 NOT_FOUND, id가 숫자가 아니면 400 INVALID_INPUT이다.
   */
  @GetMapping("/api/facilities/{facilityId}")
  public ApiResponse<FacilityDetailResponse> getFacility(
      @AuthenticationPrincipal LoginUser user, @PathVariable Long facilityId) {
    Long userId = user == null ? null : user.userId();
    return ApiResponse.ok(facilityService.getFacility(userId, facilityId));
  }

  /**
   * GET /api/facilities/{facilityId}/slots — 슬롯 목록 (docs/api-spec.md 4번). 로그인 없이도 조회한다
   * (SecurityConfig permitAll). spaceId가 없으면 첫 번째 공간, date가 없으면 DB의 오늘이다.
   *
   * <p>id가 숫자가 아니거나 date가 yyyy-MM-dd가 아니면 400 INVALID_INPUT이다. 나머지 오류는 {@link
   * FacilityService#getSlots}.
   */
  @GetMapping("/api/facilities/{facilityId}/slots")
  public ApiResponse<SlotListResponse> getSlots(
      @AuthenticationPrincipal LoginUser user,
      @PathVariable Long facilityId,
      @RequestParam(required = false) Long spaceId,
      @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE)
          LocalDate date) {
    Long userId = user == null ? null : user.userId();
    return ApiResponse.ok(facilityService.getSlots(userId, facilityId, spaceId, date));
  }
}
