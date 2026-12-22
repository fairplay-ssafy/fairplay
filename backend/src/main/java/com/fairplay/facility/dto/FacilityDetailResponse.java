package com.fairplay.facility.dto;

import com.fasterxml.jackson.databind.JsonNode;
import java.time.LocalDate;
import java.util.List;

/**
 * 시설 상세 (docs/api-spec.md 4번 GET /api/facilities/{facilityId}). 필드 순서는 명세 예시와 같다.
 *
 * <p>값이 없을 수 있는 필드는 키를 두고 null로 내린다. distanceKm는 거리 계산(#34)에서 채우며 지금은 항상 null이다.
 * todayOpenTime·todayCloseTime·minPrice는 DB 오늘의 ACTIVE 공간 ACTIVE 슬롯 기준이고, 슬롯이 없으면 셋 다 null이다.
 *
 * @param todayOpenTime "HH:mm"
 * @param todayCloseTime "HH:mm". 다음 날 00:00에 끝나면 "24:00"
 * @param info facility.info_json 그대로. 없으면 빈 객체
 */
public record FacilityDetailResponse(
    Long facilityId,
    String name,
    String areaName,
    String displayAddress,
    double lat,
    double lng,
    Double distanceKm,
    String phone,
    String imageUrl,
    String payType,
    String targetInfo,
    String todayOpenTime,
    String todayCloseTime,
    Integer minPrice,
    boolean favorite,
    List<SpaceResponse> spaces,
    JsonNode info,
    CancelPolicyResponse cancelPolicy,
    String sourceUrl,
    LocalDate sourceUpdatedAt) {}
