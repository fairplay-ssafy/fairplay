package com.fairplay.facility.dto;

import java.time.LocalDate;
import java.util.List;

/**
 * 시설의 공간 하나·날짜 하나의 슬롯 목록 (docs/api-spec.md 4번). items는 시작 시각 순이다.
 *
 * @param spaceId 실제로 고른 공간. 파라미터가 없고 ACTIVE 공간도 없으면 null이고 items는 빈 목록이다
 * @param date 실제로 고른 날짜. 파라미터가 없으면 DB의 오늘
 */
public record SlotListResponse(
    Long facilityId, Long spaceId, LocalDate date, List<SlotResponse> items) {}
