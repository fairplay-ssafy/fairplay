package com.fairplay.facility.dto;

import java.util.List;

/**
 * 시설 검색 항목 (docs/api-spec.md 4번).
 *
 * <p>availableSlotCount·waitingCount는 고른 날짜의 아직 시작하지 않은 슬롯 기준이고, 시간대를 주면 그 시간대
 * 슬롯만 센다. distanceKm는 요청 좌표(없으면 기본 좌표)에서의 직선 거리를 km 소수 1자리로 반올림한 값이다.
 *
 * <p>imageUrl은 상세 응답의 imageUrl과 같은 값이고, 사진이 없으면 null이다.
 */
public record FacilitySummaryResponse(
    Long facilityId,
    String name,
    String areaName,
    List<String> sports,
    double lat,
    double lng,
    double distanceKm,
    int availableSlotCount,
    int waitingCount,
    boolean favorite,
    String imageUrl) {}
