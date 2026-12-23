package com.fairplay.facility;

import java.util.Map;

/** 서울시 원본의 장소명({@code 상위>세부})을 화면에 보일 시설 이름으로 바꾼다. */
final class FacilityNames {

  /** 규칙만으로 다듬을 수 없는 상위 장소. 빈 값이면 세부 이름만 쓴다. */
  private static final Map<String, String> PARENT_OVERRIDES =
      Map.of("보라매공원 관리사무소.", "보라매공원", "서울특별시 산악문화체험센터", "");

  private static final String TEST_SUFFIX = " 테스트";

  private FacilityNames() {}

  static String display(String place) {
    int separator = place.indexOf('>');
    String name =
        separator < 0
            ? place.strip()
            : join(place.substring(0, separator).strip(), place.substring(separator + 1).strip());
    return name.endsWith(TEST_SUFFIX)
        ? name.substring(0, name.length() - TEST_SUFFIX.length()).strip()
        : name;
  }

  private static String join(String parent, String child) {
    String head = PARENT_OVERRIDES.getOrDefault(parent, parent);
    if (head.isEmpty() || child.startsWith(head.split(" ")[0])) {
      return child;
    }
    return head + " " + child;
  }
}
