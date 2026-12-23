package com.fairplay.facility;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class FacilityNamesTest {

  @ParameterizedTest
  @CsvSource({
    "서울숲>서울숲 테니스장 테스트, 서울숲 테니스장",
    "난지물재생센터>난지물재생센터 테니스장, 난지물재생센터 테니스장",
    "망원유수지 풋살장>망원유수지 풋살구장, 망원유수지 풋살구장",
    "서울월드컵경기장>풋살구장, 서울월드컵경기장 풋살구장",
    "보라매공원 관리사무소.>인조잔디축구장, 보라매공원 인조잔디축구장",
    "서울특별시 산악문화체험센터>난지천 공원 풋살장, 난지천 공원 풋살장",
    "삼청테니스장, 삼청테니스장"
  })
  void cleansPlaceName(String place, String expected) {
    assertThat(FacilityNames.display(place)).isEqualTo(expected);
  }
}
