package com.fairplay.facility;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 일반 검색어의 서울 자치구 약칭을 정식 이름으로 바꾼다 (docs/api-spec.md 4번 "일반 검색어와 자치구 판정").
 *
 * <p>공백으로 나눈 단어 하나를 받는다. 단어 전체가 정식 이름이거나 {@code 구}를 뺀 두 글자 이상 약칭과 같을 때만 바꾸고, 단어 일부(예: {@code
 * 강서체육센터}, {@code 강남구청})는 지역으로 보지 않는다. 한 글자인 {@code 중}은 약칭으로 인식하지 않는다.
 */
final class SeoulDistricts {

  /** 서울 25개 자치구 정식 이름. */
  static final List<String> NAMES =
      List.of(
          "종로구", "중구", "용산구", "성동구", "광진구", "동대문구", "중랑구", "성북구", "강북구", "도봉구", "노원구", "은평구",
          "서대문구", "마포구", "양천구", "강서구", "구로구", "금천구", "영등포구", "동작구", "관악구", "서초구", "강남구", "송파구",
          "강동구");

  private static final int MIN_SHORT_NAME_LENGTH = 2;

  private static final Map<String, String> SHORT_NAMES = shortNames();

  private SeoulDistricts() {}

  /** 단어가 자치구 약칭과 정확히 같으면 정식 이름, 아니면 그대로 준다. */
  static String normalize(String token) {
    return SHORT_NAMES.getOrDefault(token, token);
  }

  private static Map<String, String> shortNames() {
    Map<String, String> map = new HashMap<>();
    for (String name : NAMES) {
      String shortName = name.substring(0, name.length() - 1);
      if (shortName.length() >= MIN_SHORT_NAME_LENGTH) {
        map.put(shortName, name);
      }
    }
    return Map.copyOf(map);
  }
}
