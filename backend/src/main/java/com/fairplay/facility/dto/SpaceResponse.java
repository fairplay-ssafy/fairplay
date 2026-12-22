package com.fairplay.facility.dto;

/** 시설의 예약 공간 (docs/api-spec.md 4번 시설 상세 spaces). 공간 선택 칩 순서는 spaceNo 순이다. */
public record SpaceResponse(Long spaceId, int spaceNo, String name, String sport) {}
