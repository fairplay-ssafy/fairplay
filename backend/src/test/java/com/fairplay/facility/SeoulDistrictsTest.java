package com.fairplay.facility;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class SeoulDistrictsTest {

  @Test
  void hasTwentyFiveDistricts() {
    assertThat(SeoulDistricts.NAMES)
        .hasSize(25)
        .doesNotHaveDuplicates()
        .allMatch(n -> n.endsWith("구"));
  }

  @ParameterizedTest
  @CsvSource({
    "강남구, 강남구",
    "강남, 강남구",
    "강서, 강서구",
    "동대문, 동대문구",
    "영등포, 영등포구",
    "서대문, 서대문구",
    "중구, 중구",
    "중, 중",
    "강서체육센터, 강서체육센터",
    "강남구청, 강남구청",
    "강남구테니스, 강남구테니스",
    "테니스, 테니스",
    "강, 강",
    "구, 구"
  })
  void normalizesOnlyWholeShortName(String token, String expected) {
    assertThat(SeoulDistricts.normalize(token)).isEqualTo(expected);
  }

  @Test
  void normalizesEveryShortNameOfAtLeastTwoLetters() {
    for (String name : SeoulDistricts.NAMES) {
      String shortName = name.substring(0, name.length() - 1);
      String expected = shortName.length() >= 2 ? name : shortName;
      assertThat(SeoulDistricts.normalize(shortName)).as(name).isEqualTo(expected);
      assertThat(SeoulDistricts.normalize(name)).isEqualTo(name);
    }
  }
}
