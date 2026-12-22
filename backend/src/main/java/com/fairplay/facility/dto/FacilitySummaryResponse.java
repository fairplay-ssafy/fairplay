package com.fairplay.facility.dto;

import java.util.List;

/**
 * 시설 검색 항목 (docs/api-spec.md 4번).
 *
 * <p>availableSlotCount·waitingCount는 고른 날짜의 아직 시작하지 않은 슬롯 기준이다. distanceKm는 거리 계산(#34)에서
 * 추가한다.
 */
public record FacilitySummaryResponse(
    Long facilityId,
    String name,
    String areaName,
    List<String> sports,
    double lat,
    double lng,
    int availableSlotCount,
    int waitingCount,
    boolean favorite) {}
