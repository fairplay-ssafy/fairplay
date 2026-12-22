package com.fairplay.facility.dto;

import java.util.List;

/** 시설 검색 결과. count는 items 수다 (docs/api-spec.md 4번). */
public record FacilityListResponse(int count, List<FacilitySummaryResponse> items) {}
