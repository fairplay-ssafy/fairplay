package com.fairplay.facility;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class FacilityNoticeParserTest {
  private final FacilityNoticeParser parser = new FacilityNoticeParser();

  @Test
  @DisplayName("표의 비어 있는 평일 열이 주말 요금과 조명료의 위치를 바꾸지 않는다")
  void preservesMissingTableCells() {
    String table =
        """
        <table>
          <tr><th>평일</th><th>주말</th><th>조명</th><th>기준</th></tr>
          <tr><td>%s</td><td>8,000원</td><td>3,000원</td><td>1시간</td></tr>
        </table>
        """;
    for (String missing : List.of("", "미정")) {
      assertThat(parser.parse(List.of(table.formatted(missing)), false).get("fees"))
          .isEqualTo(List.of(Map.of("label", "주말·공휴일 1시간", "amount", 8000)));
    }
  }

  @Test
  @DisplayName("서로 다른 표의 헤더를 재사용하거나 병합 셀의 열을 추측하지 않는다")
  void omitsUnalignedTables() {
    String text =
        """
        <table><tr><th>평일</th><th>주말</th><th>기준</th></tr></table>
        <table><tr><td>2,000원</td><td>3,000원</td><td>1시간</td></tr></table>
        <table>
          <tr><th colspan="2">평일</th><th>주말</th><th>기준</th></tr>
          <tr><td>2,000원</td><td>3,000원</td><td>1시간</td></tr>
        </table>
        """;
    assertThat(parser.parse(List.of(text), false)).doesNotContainKey("fees");
  }

  @Test
  @DisplayName("응봉 원본에서 요일별 기본료와 초과 1시간 요금을 분리한다")
  void parsesEungbongNotice() throws IOException {
    assertThat(parser.parse(List.of(notice("S251121100349891778")), false).get("fees"))
        .isEqualTo(
            List.of(
                Map.of("label", "평일 초과 1시간", "amount", 2000),
                Map.of("label", "평일 1시간", "amount", 4000),
                Map.of("label", "주말·공휴일 초과 1시간", "amount", 2600),
                Map.of("label", "주말·공휴일 1시간", "amount", 5200)));
  }

  @Test
  @DisplayName("신도림 원본의 평일 2시간 대관료를 환산하고 야간·수수료를 제외한다")
  void normalizesSindorimBaseRate() throws IOException {
    assertThat(parser.parse(List.of(notice("S261109093917123957")), false).get("fees"))
        .isEqualTo(List.of(Map.of("label", "평일 1시간", "amount", 5000)));
  }

  @Test
  @DisplayName("조명 요금과 이용 수수료만 확인되면 유료 시설의 기본료를 생략한다")
  void omitsOptionFees() throws IOException {
    String notice = notice("S250509123306071137");
    assertThat(parser.parse(List.of(notice, "평일 조명 1시간 5,500원\n주말 재발급 수수료 1시간 1,000원"), false))
        .doesNotContainKey("fees");
  }

  @Test
  @DisplayName("삼청 원본의 1시간 라이트 요금을 대관료로 사용하지 않는다")
  void doesNotUseSamcheongLightingRate() throws IOException {
    assertThat(parser.parse(List.of(notice("S261110122224169760")), false).toString())
        .doesNotContain("amount=5500");
  }

  @Test
  @DisplayName("한남 원본의 예약 오픈 안내를 보존한다")
  void readsHannamOpeningNotice() throws IOException {
    assertThat(parser.parse(List.of(notice("S261112134318815639")), false))
        .containsEntry("reservationOpen", "매월 2회");
  }

  @Test
  @DisplayName("잠실 원본의 요일별 연속 운영 시간을 보존하고 상충하는 하절기 운영 시간은 생략한다")
  void parsesContinuousOperatingHoursFromJamsil() throws IOException {
    var conversion = new FacilitySeedConverter().convert(snapshot());
    var facility =
        conversion.facilities().stream()
            .filter(
                group ->
                    group.spaces().stream()
                        .flatMap(space -> space.sources().stream())
                        .anyMatch(source -> source.id().equals("S250211135036404614")))
            .findFirst()
            .orElseThrow();

    assertThat(parser.parse(facility).get("hours"))
        .isInstanceOfSatisfying(
            List.class,
            values -> {
              assertThat(values)
                  .contains(
                      Map.of("season", "동절기", "dayType", "평일", "open", "07:00", "close", "23:00"),
                      Map.of(
                          "season", "동절기", "dayType", "주말·공휴일", "open", "07:00", "close", "23:00"));
              assertThat(values.toString()).doesNotContain("하절기");
            });
  }

  @Test
  @DisplayName("계절별 운영 시간 사이 공백을 운영 시간으로 만들지 않는다")
  void doesNotJoinDiscontinuousWindows() {
    assertThat(parser.parse(List.of("체육시설 이용시간: 매일 하절기 07시~09시, 13시~18시"), true))
        .doesNotContainKey("hours");
  }

  @Test
  @DisplayName("무료인 시설의 요금은 안내문 확인 여부와 무관하게 0원이다")
  void recordsFreeFacilities() {
    assertThat(parser.parse(List.of(), true).get("fees"))
        .isEqualTo(
            List.of(
                Map.of("label", "평일 1시간", "amount", 0),
                Map.of("label", "주말·공휴일 1시간", "amount", 0)));
  }

  @Test
  @DisplayName("HTML 표의 셀을 유지하고 계절별 운영 시간과 시설 정보를 추출한다")
  void parsesStructuredNotice() {
    String notice =
        """
        <table>
          <tr><th>평일</th><th>주말·공휴일</th><th>기준</th></tr>
          <tr><td><p>4,000원</p></td><td>6,000원</td><td>2시간</td></tr>
          <tr><td>하절기</td><td>평일</td><td>06:00~22:00</td></tr>
          <tr><td>동절기</td><td>토·공휴일</td><td>08시~20시</td></tr>
        </table>
        <p>시설 현황: 하드코트 2면 &amp; 조명</p>
        <p>감면 대상: 서울시 기준</p>
        <p>예약 오픈: 매월 15일 10시</p>
        """;
    assertThat(parser.parse(List.of(notice), false))
        .containsEntry(
            "fees",
            List.of(
                Map.of("label", "평일 1시간", "amount", 2000),
                Map.of("label", "주말·공휴일 1시간", "amount", 3000)))
        .containsEntry(
            "hours",
            List.of(
                Map.of("season", "하절기", "dayType", "평일", "open", "06:00", "close", "22:00"),
                Map.of("season", "동절기", "dayType", "주말·공휴일", "open", "08:00", "close", "20:00")))
        .containsEntry("facilityStatus", "하드코트 2면 & 조명")
        .containsEntry("feeNote", "서울시 기준")
        .containsEntry("reservationOpen", "매월 15일 10시");
  }

  @Test
  @DisplayName("같은 조건의 금액이 다르거나 시간 환산이 불가능하면 해당 항목을 생략한다")
  void omitsConflictingOrIncompleteFields() {
    assertThat(
            parser.parse(
                List.of(
                    "평일 1시간 4,000원\n주말 2시간 3,001원\n시설 현황: A코트",
                    "평일 1시간 5,000원\n주말 요금 1,000원\n시설 현황: B코트",
                    "하절기 평일 예약 접수 08:00~09:00\n초과 예약자분에게 1시간당 13,750원"),
                false))
        .isEmpty();
  }

  private static String notice(String serviceId) throws IOException {
    var rows = snapshot().path("DATA");
    for (var row : rows) {
      if (row.path("svcid").asText().equals(serviceId)) {
        return row.path("dtlcont").asText();
      }
    }
    throw new IllegalArgumentException(serviceId);
  }

  private static com.fasterxml.jackson.databind.JsonNode snapshot() throws IOException {
    var path = Path.of("..", "data", "raw", "서울시 체육시설 공공서비스예약 정보.json");
    return new ObjectMapper().readTree(Files.readAllBytes(path));
  }
}
