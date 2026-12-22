package com.fairplay.facility.dto;

import java.time.LocalDate;

/**
 * GET /api/facilities의 쿼리 파라미터 (docs/api-spec.md 4번). 값의 의미와 검증은 FacilityService.search가 정한다.
 *
 * <p>available·favorite 말고는 모두 null일 수 있다.
 *
 * @param timeFrom "HH:mm"
 * @param timeTo "HH:mm" 또는 "24:00"
 */
public record SearchFacilitiesRequest(
    String q,
    String sport,
    LocalDate date,
    boolean available,
    String timeFrom,
    String timeTo,
    Double lat,
    Double lng,
    Double radiusKm,
    String sort,
    boolean favorite) {}
