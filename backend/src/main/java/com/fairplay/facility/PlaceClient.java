package com.fairplay.facility;

import java.util.List;

/** 지역 이름을 좌표로 바꾼다. 테스트에서는 가짜로 바꾼다. */
interface PlaceClient {

  /**
   * @return 찾지 못하면 비어 있다. 같은 이름이 여러 구에 있으면 구마다 하나씩 돌려준다
   * @throws com.fairplay.global.error.BusinessException 호출 실패·시간 초과·응답 해석 실패면 INTERNAL_ERROR
   */
  List<Place> find(String name);

  /** district는 구(또는 시) 이름이다. */
  record Place(String district, double lat, double lng) {}
}
