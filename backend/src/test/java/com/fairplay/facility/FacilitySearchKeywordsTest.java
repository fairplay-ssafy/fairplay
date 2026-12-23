package com.fairplay.facility;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** {@link FacilityService#likePatterns}: q를 단어별 LIKE 패턴으로 바꾸는 규칙 (docs/api-spec.md 4번). */
class FacilitySearchKeywordsTest {

  @Test
  @DisplayName("null·빈 값·공백뿐인 q는 빈 목록이다")
  void emptyWhenBlank() {
    assertThat(FacilityService.likePatterns(null)).isEmpty();
    assertThat(FacilityService.likePatterns("")).isEmpty();
    assertThat(FacilityService.likePatterns("   ")).isEmpty();
    assertThat(FacilityService.likePatterns("\u3000\u00A0\t")).isEmpty();
  }

  @Test
  @DisplayName("유니코드 공백으로 나누고 단어마다 자치구 약칭을 정식 이름으로 바꾼다")
  void splitsAndNormalizes() {
    assertThat(FacilityService.likePatterns(" 강남\u3000테니스\u00A0 중 "))
        .containsExactly("%강남구%", "%테니스%", "%중%");
    assertThat(FacilityService.likePatterns("강남구테니스")).containsExactly("%강남구테니스%");
  }

  @Test
  @DisplayName("정규화 뒤 같은 단어는 한 번만 넣는다")
  void removesDuplicates() {
    assertThat(FacilityService.likePatterns("강남 강남구 테니스 테니스")).containsExactly("%강남구%", "%테니스%");
  }

  @Test
  @DisplayName("단어마다 %, _, \\를 이스케이프한다")
  void escapesEachWord() {
    assertThat(FacilityService.likePatterns("100% A_B C\\D"))
        .containsExactly("%100\\%%", "%A\\_B%", "%C\\\\D%");
  }
}
